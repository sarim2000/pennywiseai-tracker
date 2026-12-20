# Autocent web server

Ktor server that serves the Autocent user guide, the live SMS and email parser tester, and the supported banks directory. Based on [PennyWise](https://pennywise.zynth.dev).

## What it serves

- User guide hub at `/` and `/guide` with step-by-step walkthroughs and search
- Live SMS and email parser tester at `/tools/parse` (powered by `parser-core`)
- Supported banks directory for 185 banks across 27 countries at `/banks`
- Dark UI with PennyWise attribution in the footer of every page

## Prerequisites

- Java 21 or higher (not needed when running with Docker Compose)
- PostgreSQL database

## Local setup

1. Clone the repository:
   ```bash
   git clone https://github.com/paresh996/autocent.git
   cd autocent/pennywise-web/server
   ```

2. Set environment variables:
   ```bash
   cp .env.example .env.local
   # Edit .env.local with your database password
   ```

3. Build the jar:
   ```bash
   cd ../
   ./gradlew :server:shadowJar
   ```

4. Run the server:
   ```bash
   DATABASE_PASSWORD=your_password java -jar server/build/libs/server-all.jar
   ```

   Open `http://localhost:8080`.

## Running with Docker Compose

From `pennywise-web/`, build and start the container directly (`docker-compose.yml` uses the repository root as build context, so `parser-core` is copied automatically):

```bash
cd autocent/pennywise-web
docker compose up -d --build
```

Set `POSTGRES_DOCKER_NETWORK`, `DATABASE_URL`, `DATABASE_USER`, and `DATABASE_PASSWORD` to match your existing Postgres container.

## Database config

`src/main/resources/application.yaml` reads PostgreSQL settings from environment variables:

```yaml
postgres:
  url: ${DATABASE_URL:jdbc:postgresql://localhost:5432/pennywise}
  user: ${DATABASE_USER:postgres}
  password: ${DATABASE_PASSWORD:postgres}
```

## Endpoints

- `GET /` and `GET /guide`: User guide hub
- `GET /guide/{slug}`: Guide pages and troubleshooting
- `GET /tools/parse`: SMS and email parser tool
- `GET /banks`: Supported banks and country pages
- `POST /htmx/parse`: Parse SMS (HTMX)
- `POST /htmx/parse-email`: Parse email or `.eml` (HTMX)
- `POST /api/report`: Submit parsing report
- `GET /static/*`: Static assets

## License

AGPL-3.0, see `LICENSE` in the repository root.
