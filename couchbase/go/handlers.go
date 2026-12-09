package main

import (
	"context"
	"encoding/json"
	"errors"
	"log"
	"net/http"
	"slices"
	"strconv"
	"strings"

	"github.com/couchbase/gocb/v2"
)

const (
	defaultTier         = "bronze"
	msgCustomerNotFound = "customer not found"
)

var (
	tiers = []string{"gold", "silver", "bronze"}

	_ http.ResponseWriter = (*statusRecorder)(nil)
)

type customer struct {
	ID    int64  `json:"id"`
	Name  string `json:"name"`
	Email string `json:"email"`
	Tier  string `json:"tier"`
	Phone string `json:"phone,omitempty"`
}

type cartItem struct {
	SKU string `json:"sku"`
	Qty int64  `json:"qty"`
}

type cart struct {
	CustomerID int64      `json:"customer_id"`
	Items      []cartItem `json:"items"`
	ItemCount  int64      `json:"item_count"`
}

type session struct {
	CustomerID int64  `json:"customer_id"`
	Token      string `json:"token"`
}

func (a *app) health(w http.ResponseWriter, r *http.Request) {
	if _, err := a.customers.Exists(seqKey, &gocb.ExistsOptions{Context: r.Context()}); err != nil {
		log.Printf("health check failed: %v", err)
		writeError(w, http.StatusServiceUnavailable, err.Error())
		return
	}
	writeJSON(w, http.StatusOK, map[string]string{"status": "ok"})
}

func (a *app) getCustomer(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}

	res, err := a.customers.Get(docKey("customer", id), &gocb.GetOptions{Context: r.Context()})
	switch {
	case errors.Is(err, gocb.ErrDocumentNotFound):
		writeError(w, http.StatusNotFound, msgCustomerNotFound)
	case err != nil:
		serverError(w, r, err)
	default:
		writeDocument(w, r, res, true)
	}
}

func (a *app) createCustomer(w http.ResponseWriter, r *http.Request) {
	c, id, ok := decodeCustomer(w, r)
	if !ok {
		return
	}

	if id != nil {
		c.ID = *id
	} else {
		opts := &gocb.IncrementOptions{Initial: 1, Delta: 1, Context: r.Context()}
		res, err := a.customers.Binary().Increment(seqKey, opts)
		if err != nil {
			serverError(w, r, err)
			return
		}
		c.ID = int64(res.Content())
	}

	res, err := a.customers.Insert(docKey("customer", c.ID), c, &gocb.InsertOptions{Context: r.Context()})
	switch {
	case errors.Is(err, gocb.ErrDocumentExists):
		writeError(w, http.StatusConflict, "customer already exists")
	case err != nil:
		serverError(w, r, err)
	default:
		w.Header().Set("Location", "/customers/"+strconv.FormatInt(c.ID, 10))
		setETag(w, res.Cas())
		writeJSON(w, http.StatusCreated, c)
	}
}

func (a *app) replaceCustomer(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}
	c, _, ok := decodeCustomer(w, r)
	if !ok {
		return
	}
	cas, ok := ifMatch(w, r)
	if !ok {
		return
	}

	c.ID = id
	opts := &gocb.ReplaceOptions{Cas: cas, Context: r.Context()}
	res, err := a.customers.Replace(docKey("customer", id), c, opts)
	switch {
	case errors.Is(err, gocb.ErrDocumentNotFound):
		writeError(w, http.StatusNotFound, msgCustomerNotFound)
	case errors.Is(err, gocb.ErrCasMismatch):
		writeError(w, http.StatusPreconditionFailed, "customer was modified")
	case err != nil:
		serverError(w, r, err)
	default:
		setETag(w, res.Cas())
		writeJSON(w, http.StatusOK, c)
	}
}

func (a *app) deleteCustomer(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}

	_, err := a.customers.Remove(docKey("customer", id), &gocb.RemoveOptions{Context: r.Context()})
	if errors.Is(err, gocb.ErrDocumentNotFound) {
		writeError(w, http.StatusNotFound, msgCustomerNotFound)
		return
	}
	if err != nil {
		serverError(w, r, err)
		return
	}

	if err := removeOptional(r.Context(), a.carts, docKey("cart", id)); err != nil {
		serverError(w, r, err)
		return
	}
	if err := removeOptional(r.Context(), a.sessions, docKey("session", id)); err != nil {
		serverError(w, r, err)
		return
	}
	w.WriteHeader(http.StatusNoContent)
}

func (a *app) getContact(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}

	specs := []gocb.LookupInSpec{
		gocb.GetSpec("email", nil),
		gocb.ExistsSpec("phone", nil),
	}
	opts := &gocb.LookupInOptions{Context: r.Context()}
	res, err := a.customers.LookupIn(docKey("customer", id), specs, opts)
	if errors.Is(err, gocb.ErrDocumentNotFound) {
		writeError(w, http.StatusNotFound, msgCustomerNotFound)
		return
	}
	if err != nil {
		serverError(w, r, err)
		return
	}

	var contact struct {
		Email    string `json:"email"`
		HasPhone bool   `json:"has_phone"`
	}
	if err := res.ContentAt(0, &contact.Email); err != nil {
		serverError(w, r, err)
		return
	}
	contact.HasPhone = res.Exists(1)
	writeJSON(w, http.StatusOK, contact)
}

func (a *app) addCartItem(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}
	var item cartItem
	if !decodeBody(w, r, &item) {
		return
	}
	if item.SKU == "" || item.Qty < 1 {
		writeError(w, http.StatusBadRequest, "sku is required and qty must be at least 1")
		return
	}
	if !a.requireCustomer(w, r, id) {
		return
	}

	specs := []gocb.MutateInSpec{
		gocb.UpsertSpec("customer_id", id, nil),
		gocb.ArrayAppendSpec("items", item, &gocb.ArrayAppendSpecOptions{CreatePath: true}),
		gocb.IncrementSpec("item_count", item.Qty, &gocb.CounterSpecOptions{CreatePath: true}),
	}
	opts := &gocb.MutateInOptions{StoreSemantic: gocb.StoreSemanticsUpsert, Context: r.Context()}
	res, err := a.carts.MutateIn(docKey("cart", id), specs, opts)
	if err != nil {
		serverError(w, r, err)
		return
	}

	out := struct {
		CustomerID int64 `json:"customer_id"`
		ItemCount  int64 `json:"item_count"`
	}{CustomerID: id}
	if err := res.ContentAt(2, &out.ItemCount); err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, http.StatusOK, out)
}

func (a *app) getCart(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}

	res, err := a.carts.Get(docKey("cart", id), &gocb.GetOptions{Context: r.Context()})
	switch {
	case errors.Is(err, gocb.ErrDocumentNotFound):
		writeJSON(w, http.StatusOK, cart{CustomerID: id, Items: []cartItem{}})
	case err != nil:
		serverError(w, r, err)
	default:
		writeDocument(w, r, res, false)
	}
}

func (a *app) createSession(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}
	if !a.requireCustomer(w, r, id) {
		return
	}

	s := session{CustomerID: id, Token: "sess-" + strconv.FormatInt(id, 10)}
	opts := &gocb.UpsertOptions{Expiry: sessionExpiry, Context: r.Context()}
	if _, err := a.sessions.Upsert(docKey("session", id), s, opts); err != nil {
		serverError(w, r, err)
		return
	}
	writeJSON(w, http.StatusCreated, s)
}

func (a *app) getSession(w http.ResponseWriter, r *http.Request) {
	id, ok := pathID(w, r)
	if !ok {
		return
	}

	opts := &gocb.GetAndTouchOptions{Context: r.Context()}
	res, err := a.sessions.GetAndTouch(docKey("session", id), sessionExpiry, opts)
	switch {
	case errors.Is(err, gocb.ErrDocumentNotFound):
		writeError(w, http.StatusNotFound, "session not found")
	case err != nil:
		serverError(w, r, err)
	default:
		writeDocument(w, r, res, false)
	}
}

// requireCustomer writes a 404 or 500 and returns false unless the customer document exists.
func (a *app) requireCustomer(w http.ResponseWriter, r *http.Request, id int64) bool {
	res, err := a.customers.Exists(docKey("customer", id), &gocb.ExistsOptions{Context: r.Context()})
	if err != nil {
		serverError(w, r, err)
		return false
	}
	if !res.Exists() {
		writeError(w, http.StatusNotFound, msgCustomerNotFound)
		return false
	}
	return true
}

func removeOptional(ctx context.Context, col *gocb.Collection, key string) error {
	_, err := col.Remove(key, &gocb.RemoveOptions{Context: ctx})
	if errors.Is(err, gocb.ErrDocumentNotFound) {
		return nil
	}
	return err
}

// decodeCustomer reads a POST or PUT body and writes a 400 when it is unusable. The returned id is nil when
// the body has none.
func decodeCustomer(w http.ResponseWriter, r *http.Request) (customer, *int64, bool) {
	var body struct {
		ID    *int64  `json:"id"`
		Name  string  `json:"name"`
		Email string  `json:"email"`
		Tier  *string `json:"tier"`
		Phone string  `json:"phone"`
	}
	if !decodeBody(w, r, &body) {
		return customer{}, nil, false
	}
	if body.Name == "" || body.Email == "" {
		writeError(w, http.StatusBadRequest, "name and email are required")
		return customer{}, nil, false
	}

	c := customer{Name: body.Name, Email: body.Email, Tier: defaultTier, Phone: body.Phone}
	if body.Tier != nil {
		c.Tier = *body.Tier
	}
	if !slices.Contains(tiers, c.Tier) {
		writeError(w, http.StatusBadRequest, "tier must be one of gold, silver or bronze")
		return customer{}, nil, false
	}
	return c, body.ID, true
}

func decodeBody(w http.ResponseWriter, r *http.Request, v any) bool {
	if err := json.NewDecoder(r.Body).Decode(v); err != nil {
		writeError(w, http.StatusBadRequest, "malformed JSON body")
		return false
	}
	return true
}

func pathID(w http.ResponseWriter, r *http.Request) (int64, bool) {
	id, err := strconv.ParseInt(r.PathValue("id"), 10, 64)
	if err != nil {
		writeError(w, http.StatusBadRequest, "customer id must be an integer")
		return 0, false
	}
	return id, true
}

// ifMatch parses the If-Match header as a quoted CAS. No header yields 0, which Replace treats as no check.
func ifMatch(w http.ResponseWriter, r *http.Request) (gocb.Cas, bool) {
	v := r.Header.Get("If-Match")
	if v == "" {
		return 0, true
	}
	cas, err := strconv.ParseUint(strings.Trim(v, `"`), 10, 64)
	if err != nil {
		writeError(w, http.StatusBadRequest, "If-Match must be a CAS value")
		return 0, false
	}
	return gocb.Cas(cas), true
}

func docKey(kind string, id int64) string {
	return kind + "::" + strconv.FormatInt(id, 10)
}

// writeDocument responds with a stored document as is, whichever demo app wrote it, rather than
// round-tripping it through a struct that would drop fields this app does not know.
func writeDocument(w http.ResponseWriter, r *http.Request, res *gocb.GetResult, withETag bool) {
	var doc json.RawMessage
	if err := res.Content(&doc); err != nil {
		serverError(w, r, err)
		return
	}
	if withETag {
		setETag(w, res.Cas())
	}
	writeJSON(w, http.StatusOK, doc)
}

func setETag(w http.ResponseWriter, cas gocb.Cas) {
	w.Header().Set("ETag", `"`+strconv.FormatUint(uint64(cas), 10)+`"`)
}

func writeJSON(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	if err := json.NewEncoder(w).Encode(v); err != nil {
		log.Printf("failed to write response: %v", err)
	}
}

func writeError(w http.ResponseWriter, status int, msg string) {
	writeJSON(w, status, map[string]string{"error": msg})
}

// serverError logs an unexpected failure and returns its message as a 500.
func serverError(w http.ResponseWriter, r *http.Request, err error) {
	log.Printf("%s %s failed: %v", r.Method, r.URL.Path, err)
	writeError(w, http.StatusInternalServerError, err.Error())
}

// jsonFallback swaps ServeMux's plain text 404 and 405 answers for JSON errors. ServeMux still decides
// which one applies and which methods go in the Allow header.
func jsonFallback(mux *http.ServeMux) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		h, pattern := mux.Handler(r)
		if pattern != "" {
			mux.ServeHTTP(w, r)
			return
		}

		rec := &statusRecorder{header: http.Header{}}
		h.ServeHTTP(rec, r)
		switch rec.status {
		case http.StatusNotFound:
			writeError(w, http.StatusNotFound, "not found")
		case http.StatusMethodNotAllowed:
			w.Header().Set("Allow", rec.header.Get("Allow"))
			writeError(w, http.StatusMethodNotAllowed, "method not allowed")
		default:
			// ServeMux redirects an unmatched path that is not canonical, e.g. //nope, to its cleaned form.
			mux.ServeHTTP(w, r)
		}
	})
}

// statusRecorder keeps the status and headers a handler writes and discards its body.
type statusRecorder struct {
	header http.Header
	status int
}

func (s *statusRecorder) Header() http.Header {
	return s.header
}

func (s *statusRecorder) Write(b []byte) (int, error) {
	return len(b), nil
}

func (s *statusRecorder) WriteHeader(status int) {
	s.status = status
}
