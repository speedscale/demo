FROM node:26-trixie-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --omit=dev --no-audit --fund=false

FROM node:26-trixie-slim
ENV NODE_ENV=production
WORKDIR /app
COPY --from=build /app/node_modules ./node_modules
COPY package.json index.js ./
# Numeric so Kubernetes can enforce runAsNonRoot; uid 1000 is the image's node user.
USER 1000:1000
EXPOSE 8080
CMD ["node", "index.js"]
