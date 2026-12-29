# Booking service

Fares, rides, finding a driver, cancellation, history and receipts.

Part of a ride-hailing backend built from microservices. [uber-springboot-platform](https://github.com/vdroid1331/uber-springboot-platform) has the overview, the infrastructure and the scripts that start everything.

## API

Every call needs a token, which this service checks itself. Riders and drivers are identified by the token, never by an ID in the request.

| Path | Who |
|---|---|
| `POST /api/v1/booking/quotes` | Riders. One price per car type, valid for 10 minutes. `startAddress` and `endAddress` are optional and only shown again later |
| `POST /api/v1/booking` | Riders, with `quoteId` and `paymentMethod` (`ONLINE` or `CASH`) |
| `GET /api/v1/booking?page=0&size=20` | Riders and drivers see their own rides, staff with `ride:view` see all |
| `GET /api/v1/booking/{id}` | The ride's rider and driver, services, and staff with `ride:view` |
| `GET /api/v1/booking/{id}/people` | The same. First names and ratings of both sides, and the car |
| `GET /api/v1/booking/{id}/receipt` | The same as for the ride, once it is over |
| `GET /api/v1/booking/current` | A rider or driver, for their open ride. 204 if there is none |
| `PUT /api/v1/booking/{id}/status` | The ride's driver: `CAB_ARRIVED`, `IN_RIDE` (with `startCode`), `COMPLETED` |
| `POST /api/v1/booking/{id}/cancel` | The ride's rider or driver, with a `reason`, until the ride starts |
| `GET /api/v1/booking/{id}/cancellation-fee` | The ride's rider: what cancelling costs right now |

For staff, also under `/api/v1/booking`:

| Path | Permission |
|---|---|
| `GET /search`, `/export` | `ride:view`: search, or download as CSV |
| `GET /open`, `/cities` | `ride:view`: all rides that are not over, for the live map |
| `GET /{id}/timeline` | `ride:view`: every change, and every driver who was asked |
| `POST /{id}/reassign` | `ride:manage`: take the ride from its driver and search again, until the ride starts |
| `POST /{id}/force-cancel` | `ride:manage`: also during the ride. Nobody pays |
| `GET /pricing`, `/pricing/{city}/{carType}/history` | `pricing:manage` |
| `POST /pricing/{city}/{carType}/preview`, `PUT /pricing/{city}/{carType}` | `pricing:manage`: compare, then publish |

`GET` lists for staff take `page`, `size` (up to 100), `sort` (`-createdAt` for the newest first) and filters.

Every action goes into the audit log.

`GET /internal/support/{app}/{userId}/rides` and `.../rides/{id}` are for the support service: the person's own rides, without names, addresses or IDs of others. They are not reachable through the gateway.

API docs: `/swagger-ui.html` while it runs.

## Ride rules

```mermaid
stateDiagram-v2
  [*] --> REQUESTED
  REQUESTED --> DRIVER_ASSIGNED
  REQUESTED --> NO_DRIVER_FOUND
  DRIVER_ASSIGNED --> CAB_ARRIVED
  CAB_ARRIVED --> IN_RIDE: start code
  IN_RIDE --> COMPLETED
  REQUESTED --> CANCELLED
  DRIVER_ASSIGNED --> CANCELLED
  CAB_ARRIVED --> CANCELLED
```

- Every change is recorded in `booking_status_history`, with who made it.
- A rider and a driver can each have one open ride. The primary keys of `active_rider` and `active_driver` guarantee it.
- Only the rider sees the 4-digit start code. After five wrong tries the driver has to wait a minute.
- Cancelling is free for the rider before a driver is assigned and for 2 minutes after. Then it costs ₹30, or ₹50 once the driver has arrived. Drivers cancel for free, and a rider who does not come within 5 minutes pays ₹50. `cancellation` in `application.yml` sets this.
- When a ride ends, a `payment.requested` event is saved with it. The rider cannot book again until `payment.status` says it is paid.

## Fares

Base price, distance and time, by city and car type (tables `city` and `fare_rule`), with a minimum, rounded up to whole rupees. The route comes from the location service. All amounts are whole paise. Each published price is a new version, and old ones are kept. The quote is saved and the ride uses it, so the price a rider agreed to does not change and never comes from the browser.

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
