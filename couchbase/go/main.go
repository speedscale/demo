package main

import (
	"cmp"
	"context"
	"fmt"
	"log"
	"net/http"
	"os"
	"os/signal"
	"syscall"
	"time"

	"github.com/couchbase/gocb/v2"
)

const (
	scopeName       = "shop"
	seqKey          = "customer::seq"
	sessionExpiry   = 1800 * time.Second
	readyTimeout    = 30 * time.Second
	shutdownTimeout = 10 * time.Second
)

var seedCustomers = []customer{
	{ID: 1, Name: "Ada Lovelace", Email: "ada@example.com", Tier: "gold", Phone: "+1-555-0101"},
	{ID: 2, Name: "Grace Hopper", Email: "grace@example.com", Tier: "silver"},
	{ID: 3, Name: "Alan Turing", Email: "alan@example.com", Tier: "bronze"},
}

type app struct {
	customers *gocb.Collection
	carts     *gocb.Collection
	sessions  *gocb.Collection
}

func main() {
	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()

	if err := run(ctx); err != nil {
		log.Fatal(err)
	}
}

func run(ctx context.Context) error {
	connStr := cmp.Or(os.Getenv("COUCHBASE_CONNSTR"), "couchbase://localhost")
	cluster, err := gocb.Connect(connStr, gocb.ClusterOptions{
		Authenticator: gocb.PasswordAuthenticator{
			Username: cmp.Or(os.Getenv("COUCHBASE_USERNAME"), "Administrator"),
			Password: cmp.Or(os.Getenv("COUCHBASE_PASSWORD"), "password"),
		},
		// App telemetry is on by default and opens a websocket to port 8091 when the server enables it.
		AppTelemetryConfig: gocb.AppTelemetryConfig{Disabled: true},
	})
	if err != nil {
		return fmt.Errorf("failed to connect to %s: %w", connStr, err)
	}
	defer cluster.Close(nil)

	bucket := cluster.Bucket(cmp.Or(os.Getenv("COUCHBASE_BUCKET"), "demo"))
	// KV only: the demo must never reach a Couchbase port other than 11210.
	err = bucket.WaitUntilReady(readyTimeout, &gocb.WaitUntilReadyOptions{
		ServiceTypes: []gocb.ServiceType{gocb.ServiceTypeKeyValue},
	})
	if err != nil {
		return fmt.Errorf("failed to wait for bucket %s: %w", bucket.Name(), err)
	}

	scope := bucket.Scope(scopeName)
	a := &app{
		customers: scope.Collection("customers"),
		carts:     scope.Collection("carts"),
		sessions:  scope.Collection("sessions"),
	}
	if err := a.seed(); err != nil {
		return err
	}

	srv := &http.Server{
		Addr:              ":" + cmp.Or(os.Getenv("PORT"), "8080"),
		Handler:           a.routes(),
		ReadHeaderTimeout: 10 * time.Second,
	}
	errCh := make(chan error, 1)
	go func() {
		errCh <- srv.ListenAndServe()
	}()
	log.Printf("listening on %s, bucket %s", srv.Addr, bucket.Name())

	select {
	case err := <-errCh:
		return fmt.Errorf("failed to serve: %w", err)
	case <-ctx.Done():
	}

	shutdownCtx, cancel := context.WithTimeout(context.Background(), shutdownTimeout)
	defer cancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		return fmt.Errorf("failed to shut down: %w", err)
	}
	return nil
}

// seed rewrites the fixed customers on every start so each run begins from the same data.
func (a *app) seed() error {
	for _, c := range seedCustomers {
		if _, err := a.customers.Upsert(docKey("customer", c.ID), c, nil); err != nil {
			return fmt.Errorf("failed to seed customer %d: %w", c.ID, err)
		}
	}

	// A delta of 0 creates the counter at the seeded count if it is missing and leaves an existing one alone.
	opts := &gocb.IncrementOptions{Initial: int64(len(seedCustomers)), Delta: 0}
	if _, err := a.customers.Binary().Increment(seqKey, opts); err != nil {
		return fmt.Errorf("failed to seed %s: %w", seqKey, err)
	}
	log.Printf("seeded %d customers", len(seedCustomers))
	return nil
}

func (a *app) routes() http.Handler {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", a.health)
	mux.HandleFunc("GET /customers/{id}", a.getCustomer)
	mux.HandleFunc("POST /customers", a.createCustomer)
	mux.HandleFunc("PUT /customers/{id}", a.replaceCustomer)
	mux.HandleFunc("DELETE /customers/{id}", a.deleteCustomer)
	mux.HandleFunc("GET /customers/{id}/contact", a.getContact)
	mux.HandleFunc("POST /customers/{id}/cart/items", a.addCartItem)
	mux.HandleFunc("GET /customers/{id}/cart", a.getCart)
	mux.HandleFunc("POST /customers/{id}/session", a.createSession)
	mux.HandleFunc("GET /customers/{id}/session", a.getSession)
	return jsonFallback(mux)
}
