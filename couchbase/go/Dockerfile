FROM golang:1.27 AS builder
WORKDIR /app
COPY go.mod go.sum ./
RUN go mod download
COPY . .
RUN CGO_ENABLED=0 GOOS=linux go build -o couchbase-go .

FROM gcr.io/distroless/static:nonroot
COPY --from=builder /app/couchbase-go /couchbase-go
EXPOSE 8080
ENTRYPOINT ["/couchbase-go"]
