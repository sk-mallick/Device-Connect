FROM node:22-alpine

WORKDIR /app

# Install production server dependencies
COPY server/package.json server/package-lock.json* ./server/
RUN cd server && npm ci --omit=dev

# Copy backend and admin dashboard
COPY server ./server
COPY admin-dashboard ./admin-dashboard

# Persistent SQLite volume mount point
RUN mkdir -p /app/server/data

WORKDIR /app/server
ENV NODE_ENV=production
ENV PORT=3000
ENV HOST=0.0.0.0

EXPOSE 3000

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD wget -qO- http://127.0.0.1:3000/api/health || exit 1

CMD ["node", "src/index.js"]
