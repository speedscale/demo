// Customer, cart and session API backed only by Couchbase key-value operations on the data service (11210).
using System.Globalization;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Serialization;
using Couchbase;
using Couchbase.Core.Exceptions;
using Couchbase.Core.Exceptions.KeyValue;
using Couchbase.Core.IO.Serializers;
using Couchbase.Diagnostics;
using Couchbase.KeyValue;
using Microsoft.AspNetCore.WebUtilities;
using IResult = Microsoft.AspNetCore.Http.IResult;

const string SeqKey = "customer::seq";
var sessionExpiry = TimeSpan.FromSeconds(1800);

string Env(string name, string fallback) =>
    Environment.GetEnvironmentVariable(name) is { Length: > 0 } value ? value : fallback;

var json = new JsonSerializerOptions
{
    PropertyNamingPolicy = JsonNamingPolicy.SnakeCaseLower,
    DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
    // The default encoder stores "+1-555-0101" as "\u002B1-555-0101", unlike the other SDKs.
    Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping,
};

var builder = WebApplication.CreateBuilder(args);
builder.Logging.AddFilter("Microsoft.AspNetCore", LogLevel.Warning);
builder.Logging.AddFilter("Couchbase", LogLevel.Warning);
builder.WebHost.UseUrls($"http://*:{Env("PORT", "8080")}");
var app = builder.Build();

// App telemetry is on by default and opens a WebSocket to the management port (8091). With it off, the SDK
// connects only to the data service on 11210.
var options = new ClusterOptions()
    .WithConnectionString(Env("COUCHBASE_CONNSTR", "couchbase://localhost"))
    .WithPasswordAuthentication(
        Env("COUCHBASE_USERNAME", "Administrator"),
        Env("COUCHBASE_PASSWORD", "password"))
    .WithSerializer(SystemTextJsonSerializer.Create(json))
    .WithLogging(app.Services.GetRequiredService<ILoggerFactory>())
    .WithAppTelemetryEnabled(false);
var cluster = await Cluster.ConnectAsync(options);
// The cluster logs through the host's logger factory, so it has to go before the host disposes that factory.
app.Lifetime.ApplicationStopped.Register(cluster.Dispose);
var bucket = await cluster.BucketAsync(Env("COUCHBASE_BUCKET", "demo"));
await bucket.WaitUntilReadyAsync(TimeSpan.FromSeconds(30),
    new WaitUntilReadyOptions().ServiceTypes(ServiceType.KeyValue));
var scope = bucket.Scope("shop");
var customers = scope.Collection("customers");
var carts = scope.Collection("carts");
var sessions = scope.Collection("sessions");

Customer[] seed =
[
    new(1, "Ada Lovelace", "ada@example.com", "gold", "+1-555-0101"),
    new(2, "Grace Hopper", "grace@example.com", "silver"),
    new(3, "Alan Turing", "alan@example.com", "bronze"),
];
foreach (var customer in seed)
    await customers.UpsertAsync(CustomerKey(customer.Id), customer);
await customers.Binary.IncrementAsync(SeqKey, new IncrementOptions().Delta(0).Initial(3));

app.UseStatusCodePages(async context =>
{
    var status = context.HttpContext.Response.StatusCode;
    var reason = ReasonPhrases.GetReasonPhrase(status).ToLowerInvariant();
    await Error(status, reason).ExecuteAsync(context.HttpContext);
});

app.Use(async (context, next) =>
{
    try
    {
        await next(context);
    }
    catch (Exception e) when (!context.Response.HasStarted)
    {
        app.Logger.LogError(e, "{Method} {Path} failed", context.Request.Method, context.Request.Path);
        context.Response.Clear();
        await Error(500, e.Message).ExecuteAsync(context);
    }
});

app.MapGet("/health", async () =>
{
    try
    {
        await customers.ExistsAsync(SeqKey);
        return Json(new { status = "ok" });
    }
    catch (Exception e)
    {
        return Error(503, e.Message);
    }
});

app.MapGet("/customers/{id}", async (string id, HttpResponse response) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    try
    {
        using var result = await customers.GetAsync(CustomerKey(customerId));
        return CustomerResult(response, result.ContentAs<JsonElement>(), result.Cas);
    }
    catch (DocumentNotFoundException)
    {
        return CustomerNotFound();
    }
});

app.MapPost("/customers", async (HttpRequest request, HttpResponse response) =>
{
    if (await ReadBody<CustomerBody>(request) is not { } body)
        return InvalidBody();
    if (body.Problem() is { } problem)
        return Error(400, problem);

    var id = body.Id;
    if (id is null)
    {
        var next = await customers.Binary.IncrementAsync(SeqKey, new IncrementOptions().Delta(1).Initial(1));
        id = (long)next.Content;
    }
    var customer = body.ToCustomer(id.Value);
    try
    {
        var result = await customers.InsertAsync(CustomerKey(customer.Id), customer);
        response.Headers.Location = $"/customers/{customer.Id}";
        return CustomerResult(response, customer, result.Cas, 201);
    }
    catch (DocumentExistsException)
    {
        return Error(409, "customer already exists");
    }
});

app.MapPut("/customers/{id}", async (string id, HttpRequest request, HttpResponse response) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    if (await ReadBody<CustomerBody>(request) is not { } body)
        return InvalidBody();
    if (body.Problem() is { } problem)
        return Error(400, problem);
    if (!TryParseCas(request.Headers.IfMatch.ToString(), out var cas))
        return Error(400, "If-Match must be a CAS value");

    var customer = body.ToCustomer(customerId);
    try
    {
        var result = await customers.ReplaceAsync(CustomerKey(customerId), customer,
            new ReplaceOptions().Cas(cas));
        return CustomerResult(response, customer, result.Cas);
    }
    catch (DocumentNotFoundException)
    {
        return CustomerNotFound();
    }
    catch (CasMismatchException)
    {
        return Error(412, "customer was modified");
    }
});

app.MapDelete("/customers/{id}", async (string id) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    try
    {
        await customers.RemoveAsync(CustomerKey(customerId));
    }
    catch (DocumentNotFoundException)
    {
        return CustomerNotFound();
    }
    await RemoveIfPresent(carts, CartKey(customerId));
    await RemoveIfPresent(sessions, SessionKey(customerId));
    return Results.NoContent();
});

app.MapGet("/customers/{id}/contact", async (string id) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    try
    {
        using var result = await customers.LookupInAsync(CustomerKey(customerId),
            specs => specs.Get("email").Exists("phone"));
        return Json(new Contact(result.ContentAs<string>(0), result.Exists(1)));
    }
    catch (DocumentNotFoundException)
    {
        return CustomerNotFound();
    }
});

app.MapPost("/customers/{id}/cart/items", async (string id, HttpRequest request) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    if (await ReadBody<CartItem>(request) is not { } item)
        return InvalidBody();
    if (string.IsNullOrEmpty(item.Sku) || item.Qty < 1)
        return Error(400, "sku is required and qty must be at least 1");
    if (!(await customers.ExistsAsync(CustomerKey(customerId))).Exists)
        return CustomerNotFound();

    using var result = await carts.MutateInAsync(CartKey(customerId),
        specs => specs
            .Upsert("customer_id", customerId)
            .ArrayAppend("items", item, createPath: true)
            .Increment("item_count", (ulong)item.Qty, createPath: true),
        mutateOptions => mutateOptions.StoreSemantics(StoreSemantics.Upsert));
    return Json(new CartCount(customerId, result.ContentAs<long>(2)));
});

app.MapGet("/customers/{id}/cart", async (string id) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    try
    {
        using var result = await carts.GetAsync(CartKey(customerId));
        return Json(result.ContentAs<JsonElement>());
    }
    catch (DocumentNotFoundException)
    {
        return Json(new Cart(customerId, [], 0));
    }
});

app.MapPost("/customers/{id}/session", async (string id) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    if (!(await customers.ExistsAsync(CustomerKey(customerId))).Exists)
        return CustomerNotFound();

    var session = new Session(customerId, $"sess-{customerId}");
    await sessions.UpsertAsync(SessionKey(customerId), session, new UpsertOptions().Expiry(sessionExpiry));
    return Json(session, 201);
});

app.MapGet("/customers/{id}/session", async (string id) =>
{
    if (!TryParseId(id, out var customerId))
        return InvalidId();
    try
    {
        using var result = await sessions.GetAndTouchAsync(SessionKey(customerId), sessionExpiry);
        return Json(result.ContentAs<JsonElement>());
    }
    catch (DocumentNotFoundException)
    {
        return Error(404, "session not found");
    }
});

await app.RunAsync();

static string CustomerKey(long id) => $"customer::{id}";
static string CartKey(long customerId) => $"cart::{customerId}";
static string SessionKey(long customerId) => $"session::{customerId}";

static bool TryParseId(string raw, out long id) =>
    long.TryParse(raw, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out id);

// A missing If-Match yields CAS 0, which the server treats as an unconditional replace.
static bool TryParseCas(string ifMatch, out ulong cas)
{
    cas = 0;
    return ifMatch.Length == 0
        || ulong.TryParse(ifMatch.Trim().Trim('"'), NumberStyles.None, CultureInfo.InvariantCulture, out cas);
}

static async Task RemoveIfPresent(ICouchbaseCollection collection, string key)
{
    try
    {
        await collection.RemoveAsync(key);
    }
    catch (DocumentNotFoundException)
    {
    }
}

// Malformed JSON, an empty body and a JSON null all come back as null.
async Task<T?> ReadBody<T>(HttpRequest request) where T : class
{
    try
    {
        return await JsonSerializer.DeserializeAsync<T>(request.Body, json);
    }
    catch (JsonException)
    {
        return null;
    }
}

IResult Json(object value, int status = 200) => Results.Json(value, json, statusCode: status);

IResult Error(int status, string message) => Json(new ErrorBody(message), status);

IResult InvalidId() => Error(400, "customer id must be an integer");

IResult InvalidBody() => Error(400, "malformed JSON body");

IResult CustomerNotFound() => Error(404, "customer not found");

IResult CustomerResult(HttpResponse response, object customer, ulong cas, int status = 200)
{
    response.Headers.ETag = $"\"{cas}\"";
    return Json(customer, status);
}

record Customer(long Id, string Name, string Email, string Tier, string? Phone = null);

// CustomerBody is a POST or PUT body. PUT ignores Id; the path supplies it.
record CustomerBody(long? Id, string? Name, string? Email, string? Tier, string? Phone)
{
    public string? Problem()
    {
        if (string.IsNullOrEmpty(Name) || string.IsNullOrEmpty(Email))
            return "name and email are required";
        if (Tier is not (null or "gold" or "silver" or "bronze"))
            return "tier must be one of gold, silver or bronze";
        return null;
    }

    public Customer ToCustomer(long id) =>
        new(id, Name!, Email!, Tier ?? "bronze", string.IsNullOrEmpty(Phone) ? null : Phone);
}

record CartItem(string? Sku, int Qty);

record Cart(long CustomerId, CartItem[] Items, long ItemCount);

record CartCount(long CustomerId, long ItemCount);

record Contact(string? Email, bool HasPhone);

record Session(long CustomerId, string Token);

record ErrorBody(string Error);
