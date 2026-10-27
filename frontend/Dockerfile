# Build estático (ADR-010, research R2). NEXT_PUBLIC_API_MOCKING não é definido
# e o `msw init` não roda aqui: o dublê do Núcleo não entra na imagem (FR-020).
FROM node:24-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build && npm run check:no-mock

FROM nginx:1.28-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/out /usr/share/nginx/html
EXPOSE 3000
