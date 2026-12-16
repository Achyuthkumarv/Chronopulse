# syntax=docker/dockerfile:1
# chronopulse-ui image. Build it from the repository root, like the other images:
#   docker build -f services/chronopulse-ui/Dockerfile .

# Stage 1: build the static files with Node (the version in .nvmrc).
FROM node:24-alpine AS build
# Optional: an Artifactory npm remote repository, for a build server without internet access.
ARG NPM_REGISTRY=
WORKDIR /src
# Dependencies first, so a code change does not reinstall them.
COPY services/chronopulse-ui/package.json services/chronopulse-ui/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm \
    if [ -n "$NPM_REGISTRY" ]; then npm config set registry "$NPM_REGISTRY"; fi \
    && npm ci --no-audit --no-fund --loglevel=error
COPY services/chronopulse-ui ./
RUN npm run build

# Stage 2: nginx serves the files and forwards the API calls (nginx.conf). Runs without root.
FROM nginxinc/nginx-unprivileged:stable-alpine
COPY services/chronopulse-ui/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /src/dist /usr/share/nginx/html
EXPOSE 8080
