import couchbase from 'couchbase'
import express from 'express'

const {
  CasMismatchError,
  DocumentExistsError,
  DocumentNotFoundError,
  LookupInSpec,
  MutateInSpec,
  ServiceType,
  StoreSemantics,
} = couchbase

const config = {
  connstr: process.env.COUCHBASE_CONNSTR || 'couchbase://localhost',
  username: process.env.COUCHBASE_USERNAME || 'Administrator',
  password: process.env.COUCHBASE_PASSWORD || 'password',
  bucket: process.env.COUCHBASE_BUCKET || 'demo',
  port: Number(process.env.PORT || 8080),
}

const seqKey = 'customer::seq'
const sessionExpiry = 1800
const readyTimeout = 30_000
const malformedBody = 'malformed JSON body'
const tiers = new Set(['gold', 'silver', 'bronze'])
const seedCustomers = [
  { id: 1, name: 'Ada Lovelace', email: 'ada@example.com', tier: 'gold', phone: '+1-555-0101' },
  { id: 2, name: 'Grace Hopper', email: 'grace@example.com', tier: 'silver' },
  { id: 3, name: 'Alan Turing', email: 'alan@example.com', tier: 'bronze' },
]

class HttpError extends Error {
  constructor(status, message) {
    super(message)
    this.status = status
    this.expose = true
  }
}

const customerKey = (id) => `customer::${id}`
const cartKey = (id) => `cart::${id}`
const sessionKey = (id) => `session::${id}`
const optionalString = (value) => value == null || typeof value === 'string'

const cluster = await couchbase.connect(config.connstr, {
  username: config.username,
  password: config.password,
  // App telemetry opens a websocket to the management port (8091). Every call must stay on KV (11210).
  appTelemetryConfig: { enabled: false },
})
const bucket = cluster.bucket(config.bucket)
await bucket.waitUntilReady(readyTimeout, { serviceTypes: [ServiceType.KeyValue] })

const scope = bucket.scope('shop')
const customers = scope.collection('customers')
const carts = scope.collection('carts')
const sessions = scope.collection('sessions')

for (const customer of seedCustomers) {
  await customers.upsert(customerKey(customer.id), customer)
}
await customers.binary().increment(seqKey, 0, { initial: 3 })

function customerId(req) {
  const value = req.params.id
  const id = Number(value)
  if (!/^[+-]?\d+$/.test(value) || !Number.isSafeInteger(id)) {
    throw new HttpError(400, 'customer id must be an integer')
  }
  return id
}

function jsonObject(body) {
  if (body === null || typeof body !== 'object' || Array.isArray(body)) {
    throw new HttpError(400, malformedBody)
  }
  return body
}

// customerFields validates a POST or PUT body and returns the stored fields other than id.
function customerFields(body) {
  if (![body.name, body.email, body.tier, body.phone].every(optionalString)) {
    throw new HttpError(400, malformedBody)
  }
  if (!body.name || !body.email) {
    throw new HttpError(400, 'name and email are required')
  }
  const tier = body.tier ?? 'bronze'
  if (!tiers.has(tier)) {
    throw new HttpError(400, 'tier must be one of gold, silver or bronze')
  }

  const fields = { name: body.name, email: body.email, tier }
  if (body.phone) {
    fields.phone = body.phone
  }
  return fields
}

function parseCas(header) {
  const cas = header.replace(/^"(.*)"$/, '$1')
  if (!/^\d+$/.test(cas)) {
    throw new HttpError(400, 'If-Match must be a CAS value')
  }
  return cas
}

function sendCustomer(res, doc, cas) {
  res.set('ETag', `"${cas}"`).json(doc)
}

async function requireCustomer(id) {
  const result = await customers.exists(customerKey(id))
  if (!result.exists) {
    throw new HttpError(404, 'customer not found')
  }
}

async function removeIfExists(collection, key) {
  try {
    await collection.remove(key)
  } catch (err) {
    if (!(err instanceof DocumentNotFoundError)) {
      throw err
    }
  }
}

function methodNotAllowed(req, res) {
  res.status(405).json({ error: 'method not allowed' })
}

function errorResponse(err) {
  if (err instanceof DocumentNotFoundError) {
    return [404, 'customer not found']
  }
  if (err instanceof DocumentExistsError) {
    return [409, 'customer already exists']
  }
  if (err instanceof CasMismatchError) {
    return [412, 'customer was modified']
  }
  if (err.type === 'entity.parse.failed') {
    return [400, malformedBody]
  }
  if (err.expose) {
    return [err.status, err.message]
  }
  return [500, err.message]
}

const app = express()
app.disable('etag')
app.disable('x-powered-by')
app.use(express.json())

app
  .route('/health')
  .get(async (req, res) => {
    try {
      await customers.exists(seqKey)
    } catch (err) {
      throw new HttpError(503, err.message)
    }
    res.json({ status: 'ok' })
  })
  .all(methodNotAllowed)

app
  .route('/customers')
  .post(async (req, res) => {
    const body = jsonObject(req.body)
    if (body.id != null && !Number.isSafeInteger(body.id)) {
      throw new HttpError(400, malformedBody)
    }
    const fields = customerFields(body)

    let id = body.id
    if (id == null) {
      const counter = await customers.binary().increment(seqKey, 1, { initial: 1 })
      id = counter.value
    }
    const doc = { id, ...fields }
    const result = await customers.insert(customerKey(id), doc)
    res.status(201).location(`/customers/${id}`)
    sendCustomer(res, doc, result.cas)
  })
  .all(methodNotAllowed)

app
  .route('/customers/:id')
  .get(async (req, res) => {
    const result = await customers.get(customerKey(customerId(req)))
    sendCustomer(res, result.content, result.cas)
  })
  .put(async (req, res) => {
    const id = customerId(req)
    const doc = { id, ...customerFields(jsonObject(req.body)) }
    const ifMatch = req.get('If-Match')
    const options = ifMatch ? { cas: parseCas(ifMatch) } : {}
    const result = await customers.replace(customerKey(id), doc, options)
    sendCustomer(res, doc, result.cas)
  })
  .delete(async (req, res) => {
    const id = customerId(req)
    await customers.remove(customerKey(id))
    await removeIfExists(carts, cartKey(id))
    await removeIfExists(sessions, sessionKey(id))
    res.status(204).end()
  })
  .all(methodNotAllowed)

app
  .route('/customers/:id/contact')
  .get(async (req, res) => {
    const result = await customers.lookupIn(customerKey(customerId(req)), [
      LookupInSpec.get('email'),
      LookupInSpec.exists('phone'),
    ])
    const email = result.content[0]
    if (email.error) {
      throw email.error
    }
    res.json({ email: email.value, has_phone: result.exists(1) })
  })
  .all(methodNotAllowed)

app
  .route('/customers/:id/cart/items')
  .post(async (req, res) => {
    const id = customerId(req)
    const { sku, qty } = jsonObject(req.body)
    if (!optionalString(sku) || (qty != null && !Number.isSafeInteger(qty))) {
      throw new HttpError(400, malformedBody)
    }
    if (!sku || qty == null || qty < 1) {
      throw new HttpError(400, 'sku is required and qty must be at least 1')
    }
    await requireCustomer(id)

    const result = await carts.mutateIn(
      cartKey(id),
      [
        MutateInSpec.upsert('customer_id', id),
        MutateInSpec.arrayAppend('items', { sku, qty }, { createPath: true }),
        MutateInSpec.increment('item_count', qty, { createPath: true }),
      ],
      { storeSemantics: StoreSemantics.Upsert },
    )
    res.json({ customer_id: id, item_count: result.content[2].value })
  })
  .all(methodNotAllowed)

app
  .route('/customers/:id/cart')
  .get(async (req, res) => {
    const id = customerId(req)
    try {
      const result = await carts.get(cartKey(id))
      res.json(result.content)
    } catch (err) {
      if (!(err instanceof DocumentNotFoundError)) {
        throw err
      }
      res.json({ customer_id: id, items: [], item_count: 0 })
    }
  })
  .all(methodNotAllowed)

app
  .route('/customers/:id/session')
  .post(async (req, res) => {
    const id = customerId(req)
    await requireCustomer(id)
    const doc = { customer_id: id, token: `sess-${id}` }
    await sessions.upsert(sessionKey(id), doc, { expiry: sessionExpiry })
    res.status(201).json(doc)
  })
  .get(async (req, res) => {
    try {
      const result = await sessions.getAndTouch(sessionKey(customerId(req)), sessionExpiry)
      res.json(result.content)
    } catch (err) {
      if (err instanceof DocumentNotFoundError) {
        throw new HttpError(404, 'session not found')
      }
      throw err
    }
  })
  .all(methodNotAllowed)

app.use((req, res) => {
  res.status(404).json({ error: 'not found' })
})

app.use((err, req, res, next) => {
  const [status, message] = errorResponse(err)
  if (status >= 500) {
    console.error(`${req.method} ${req.originalUrl}:`, err)
  }
  res.status(status).json({ error: message })
})

const server = app.listen(config.port, (err) => {
  if (err) {
    throw err
  }
  console.log(`listening on :${config.port}, bucket ${config.bucket}`)
})

async function shutdown() {
  server.close()
  await cluster.close()
}

process.once('SIGINT', shutdown)
process.once('SIGTERM', shutdown)
