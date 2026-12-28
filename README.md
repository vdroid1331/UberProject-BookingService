# Booking service

Creates rides, offers them to nearby drivers and assigns the first one who accepts.

Part of a ride-hailing backend built from microservices. [uber-springboot-platform](https://github.com/vdroid1331/uber-springboot-platform) has the overview, the infrastructure and the scripts that start everything.

## API

Every call needs a token, which this service checks itself. Riders and drivers are identified by the token, never by an ID in the request.

| Path | Who |
|---|---|
| `POST /api/v1/booking` | Riders |
| `GET /api/v1/booking/{id}` | The ride's rider and driver, services, and staff with `ride:view` |
| `PUT /api/v1/booking/{id}/driver` | Services only (the socket server) |

Only an approved driver who was offered the ride can get it. When several accept at once, one conditional database update decides, so exactly one wins.

API docs: `/swagger-ui.html` while it runs.

## Run

Java 25 and Docker are needed, and [UberSpringboot-Common](https://github.com/vdroid1331/UberSpringboot-Common) cloned next to this folder as `UberCommon`. It uses MySQL and Kafka.

```bash
./gradlew build
```

builds it and runs the tests, which start their own containers. To run it with everything else, use `scripts/start-all.sh` in the platform repo. It listens on port 8001.
