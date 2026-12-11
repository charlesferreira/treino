# One container: the API, the web pages and the MCP (README).
FROM node:24-slim AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY tsconfig.json tsconfig.build.json ./
COPY src src
RUN npm run build

FROM node:24-slim
ENV NODE_ENV=production
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --omit=dev && npm cache clean --force
COPY --from=build /app/dist dist
COPY db/migrations db/migrations
USER node
EXPOSE 8080
CMD ["node", "--import", "./dist/app-secrets.js", "dist/index.js"]
