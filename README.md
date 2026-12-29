# Booking service

Fares, all kinds of rides, finding a driver, shared cars, vouchers, chat, safety, history and receipts.

Part of a ride-hailing backend built from microservices. [uber-springboot-platform](https://github.com/vdroid1331/uber-springboot-platform) has the overview, the infrastructure and the scripts that start everything.

## API

Every call needs a token, which this service checks itself. Riders and drivers are identified by the token, never by an ID in the request.

| Path | Who |
|---|---|
| `POST /api/v1/booking/quotes` | Riders. One price per car type, valid for 10 minutes. `service` is `RIDE`, `POOL`, `RENTAL`, `INTERCITY` or `PARCEL`. Optional: `stops`, `scheduledFor`, `seats`, `rentalHours`, `promoCode`, and addresses that are only shown again later |
| `POST /api/v1/booking` | Riders, with `quoteId` and `paymentMethod` (`ONLINE`, `CASH` or `BUSINESS`), and `parcel` for a parcel |
| `GET /api/v1/booking?page=0&size=20` | Riders and drivers see their own rides, staff with `ride:view` see all |
| `GET /api/v1/booking/{id}` | The ride's rider and driver, services, and staff with `ride:view` |
| `GET /api/v1/booking/{id}/people` | The same. First names and ratings of both sides, and the car |
| `GET /api/v1/booking/{id}/receipt` | The same as for the ride, once it is over |
| `GET /api/v1/booking/current` | A rider or driver, for their open ride. 204 if there is none |
| `PUT /api/v1/booking/{id}/status` | The ride's driver: `CAB_ARRIVED`, `IN_RIDE` (with `startCode`), `COMPLETED` (for a parcel with its delivery code in the same field) |
| `POST /api/v1/booking/{id}/cancel` | The ride's rider or driver, with a `reason`, until the ride starts |
| `GET /api/v1/booking/{id}/cancellation-fee` | The ride's rider: what cancelling costs right now |
| `POST /api/v1/booking/{id}/trip/quote`, `PUT /api/v1/booking/{id}/trip` | The ride's rider: the price with a new destination or stops, then the change. The price is valid for 2 minutes |
| `POST /api/v1/booking/{id}/stops/reached` | The ride's driver: at the next stop |
| `GET /api/v1/booking/{id}/pool` | The same as for the ride: who else is in a shared car. The driver also sees all stops in order |
| `GET`, `POST /api/v1/booking/{id}/messages` | The ride's rider and driver, while it is open. Staff with `ride:manage` can read them |
| `POST /api/v1/booking/{id}/call` | The ride's rider and driver: a number that connects them without showing theirs |
| `POST /api/v1/booking/{id}/share` | The ride's rider: a token for friends |
| `GET /api/v1/booking/shared/{token}` | Everyone with the token, without signing in, until 30 minutes after the ride. No last names, codes or prices |
| `POST /api/v1/booking/{id}/sos` | The ride's rider and driver: call for help. Again to send a newer position |
| `GET /api/v1/booking/promos`, `GET`, `POST /api/v1/booking/referral` | Riders: their vouchers, their code for friends, and entering one |
| `GET /api/v1/booking/acceptance` | Drivers: how many of their offers they take |

For staff, also under `/api/v1/booking`:

| Path | Permission |
|---|---|
| `GET /search`, `/export` | `ride:view`: search, or download as CSV |
| `GET /open`, `/cities` | `ride:view`: all rides that are not over, for the live map |
| `GET /{id}/timeline` | `ride:view`: every change, and every driver who was asked |
| `POST /{id}/reassign` | `ride:manage`: take the ride from its driver and search again, until the ride starts |
| `POST /{id}/force-cancel` | `ride:manage`: also during the ride. Nobody pays |
| `GET /sos`, `POST /sos/{id}/handle` | `ride:manage`: calls for help, and what was done |
| `GET /pricing`, `/pricing/{city}/{service}/{carType}/history` | `pricing:manage` |
| `POST /pricing/{city}/{service}/{carType}/preview`, `PUT /pricing/{city}/{service}/{carType}` | `pricing:manage`: compare, then publish |
| `PUT /cities/{name}/max-surge` | `pricing:manage`: the highest price when demand is high, in percent |
| `GET /promos/all`, `POST /promos`, `PUT /promos/{id}/active` | `pricing:manage`: vouchers |
| `GET /zones` | `ride:view` |
| `POST /zones`, `PUT`, `DELETE /zones/{id}` | `pricing:manage` |

`GET` lists for staff take `page`, `size` (up to 100), `sort` (`-createdAt` for the newest first) and filters.

Every action goes into the audit log.

`GET /internal/support/{app}/{userId}/rides` and `.../rides/{id}` are for the support service: the person's own rides, without names, addresses or IDs of others. `GET /internal/zones` is for the location service. They are not reachable through the gateway.

API docs: `/swagger-ui.html` while it runs.

## Ride rules

```mermaid
stateDiagram-v2
  [*] --> REQUESTED
  [*] --> SCHEDULED
  SCHEDULED --> REQUESTED: 15 minutes before
  SCHEDULED --> CANCELLED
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
- Cancelling is free for the rider before a driver is assigned and for 2 minutes after. Then there is a fee, in India ₹30, or ₹50 once the driver has arrived. Drivers cancel for free, and a rider who does not come within 5 minutes pays the higher fee. `cancellation` in `application.yml` sets the fees for each currency.
- A ride with open stops cannot be completed, and a parcel needs the code of its recipient.
- Scheduled rides are 30 minutes to 30 days ahead, at most 5 per rider. They do not count as the open ride until the search starts.
- Up to 3 stops, for `RIDE` and `INTERCITY`. Intercity is 30 to 1000 km, a shared ride at most 60 km with 1 or 2 seats.
- When a ride ends, a `payment.requested` event is saved with it. The rider cannot book again until `payment.status` says it is paid.

## Fares

Base price, distance and time, by city, kind of ride and car type (tables `city` and `fare_rule`), with a minimum, rounded up to whole rupees, quarter dirhams or ten pence. The route comes from the location service. All amounts are whole numbers of the smallest unit of the city's currency (`INR`, `AED` or `GBP`). Fields are called `...Paise` for all three. Each published price is a new version, and old ones are kept. The quote is saved and the ride uses it, so the price a rider agreed to does not change and never comes from the browser.

Where many riders wait for few cars, the location service gives a percentage, and the city's limit applies. The rider sees it before booking. An airport adds a fee for the pickup. A voucher lowers what the rider pays, not what the driver earns: the platform pays the difference. Its last use is counted under a lock, so it cannot be taken twice.

A voucher counts only for rides in its currency.

## Shared rides

A ride of the kind `POOL` first looks for a car that is already shared. Booking tries every place for the new pickup and destination in the car's list of stops, and takes the shortest way on which nobody arrives later than they were promised and at most 3 seats are taken. The list has a version, so two riders cannot take the same place at the same moment. If no car fits, the ride looks for a driver like any other. After each stop the driver's open ride is the one of the next stop.

## Finding a driver

1. The ride is saved as `REQUESTED` together with a `ride.requested` event (outbox pattern).
2. The location service answers with `ride.candidates`. Those who can be there soonest are asked, up to 5 at once. A driver who never takes an offer counts as 4 minutes further away, others in between. At an airport the queue decides. The offers are saved and sent out as `ride.offers`.
3. The first `ride.accepted` from a driver who has an offer wins: one conditional update decides, and the database allows a driver only one ride at a time. `ride.offers` tells the others that the offer is closed.
4. If nobody accepts in 15 seconds, or everyone declines, it asks again further away. After 5, 10 and 15 km the ride ends as `NO_DRIVER_FOUND`. `matching` in `application.yml` sets the times and distances.

Every status change is published as `ride.status`, with a `revision` that grows each time. Events that arrive twice are handled once.

## Calls

`CallProvider` is the interface to a phone service that hides both numbers. `MockCallProvider` only returns a test number, and the apps say so.

## Run

Java 25 and Docker are needed, and [UberSpringboot-Common](https://github.com/vdroid1331/UberSpringboot-Common) cloned next to this folder as `UberCommon`. It uses MySQL and Kafka.

```bash
./gradlew build
```

builds it and runs the tests, which start their own containers. To run it with everything else, use `scripts/start-all.sh` in the platform repo. It listens on port 8001.
