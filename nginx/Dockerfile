# The storefront: built once, served as static files, with /api handed to the
# gateway. Served from the same origin as the API, so production needs no CORS.
FROM node:20-alpine AS build
WORKDIR /frontend
COPY frontend/package*.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
COPY frontend/ ./
# --outDir overrides vite.config.js, whose outDir still points at the
# monolith's static resources; the frontend source is left untouched.
RUN npx vite build --outDir dist --emptyOutDir

FROM nginx:1.27-alpine
COPY nginx/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /frontend/dist /usr/share/nginx/html
