# Booking service

Creates rides, finds a driver for them and keeps their status.

Part of a ride-hailing backend built from microservices. [uber-springboot-platform](https://github.com/vdroid1331/uber-springboot-platform) has the overview, the infrastructure and the scripts that start everything.

## API

Every call needs a token, which this service checks itself. Riders and drivers are identified by the token, never by an ID in the request.

| Path | Who |
|---|---|
| `POST /api/v1/booking` | Riders |
| `GET /api/v1/booking/{id}` | The ride's rider and driver, services, and staff with `ride:view` |
| `GET /api/v1/booking/current` | A rider or driver, for their open ride. 204 if there is none |
| `PUT /api/v1/booking/{id}/status` | The ride's driver (`CAB_ARRIVED`, `IN_RIDE`, `COMPLETED`, in that order) and its rider (`CANCELLED`, until the ride starts) |

API docs: `/swagger-ui.html` while it runs.

## Finding a driver

1. The ride is saved as `REQUESTED` together with a `ride.requested` event (outbox pattern).
2. The location service answers with `ride.candidates`. The offers are saved and sent out as `ride.offers`.
3. The first `ride.accepted` from a driver who has an offer wins: one conditional update decides, and the database allows a driver only one ride at a time. `ride.offers` tells the others that the offer is closed.
4. If nobody accepts in 15 seconds, or everyone declines, it asks again further away. After 5, 10 and 15 km the ride ends as `NO_DRIVER_FOUND`. `matching` in `application.yml` sets the time and distances.

Every status change is published as `ride.status`, with a `revision` that grows each time. Events that arrive twice are handled once.

## Run

Java 25 and Docker are needed, and [UberSpringboot-Common](https://github.com/vdroid1331/UberSpringboot-Common) cloned next to this folder as `UberCommon`. It uses MySQL and Kafka.

```bash
./gradlew build
```

builds it and runs the tests, which start their own containers. To run it with everything else, use `scripts/start-all.sh` in the platform repo. It listens on port 8001.
