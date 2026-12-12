# CampusPulse HTTP demo

The HTTP module is a Java 17, JDK-only HTTP server and a plain browser dashboard. The demo uses an in-memory simulator; it is for classroom demonstration only and is not a real safety system.

## Run the demo

From the repository root:

```powershell
mvn -q compile exec:java '-Dexec.mainClass=lk.ac.uom.campuspulse.http.HttpDemoMain'
```

By default, the server listens on port 8080. To choose another port:

```powershell
mvn -q compile exec:java '-Dexec.mainClass=lk.ac.uom.campuspulse.http.HttpDemoMain' '-Dcampuspulse.http.port=8081'
```

The program prints the dashboard and API URLs when ready. Open the dashboard URL in a browser. Stop the demo with Ctrl+C. The simulator updates four rooms each second and sometimes adds a warning alert when a temperature reaches 35 C.

Run the test suite with:

```powershell
mvn test
```

## Endpoint contract

All endpoints are GET-only, except that OPTIONS is answered for browser CORS preflight. Responses use UTF-8. API responses include `Access-Control-Allow-Origin: *` and `Cache-Control: no-store`. Unsupported methods return 405 with `Allow: GET, OPTIONS`; unknown paths return a JSON 404. An invalid alert limit returns JSON 400.

### `GET /api/rooms`

```json
{
  "count": 1,
  "rooms": [{
    "roomId": "B201",
    "temperature": 23.5,
    "occupancy": 65.0,
    "status": "NORMAL",
    "lastUpdated": "2026-12-02T00:00:00Z",
    "sequence": 12
  }]
}
```

`occupancy` is a percentage from 0 to 100. Room status is `NORMAL`, `WARNING`, or `INCIDENT`.

### `GET /api/alerts` and `GET /api/alerts?limit=N`

Returns up to 20 newest alerts by default. A positive or negative integer is clamped into the range 1–100; a missing, repeated, or non-numeric `limit` is rejected with 400.

```json
{
  "count": 1,
  "alerts": [{
    "id": "MOCK-1",
    "type": "WARNING",
    "roomId": "B201",
    "message": "High temperature detected: 35.6 C",
    "timestamp": "2026-12-02T00:00:00Z",
    "acknowledged": false
  }]
}
```

Alert type is `WARNING`, `INCIDENT`, or `ACK`.

### `GET /api/health`

```json
{
  "status": "UP",
  "uptimeSeconds": 12,
  "activeRooms": 4,
  "alertCount": 1,
  "timestamp": "2026-12-02T00:00:00Z"
}
```

For example, `GET /unknown` returns `{"error":"Not found"}` with status 404.

## HTTP cycle (presentation notes)

The browser opens a TCP connection to the HTTP server and sends a request line such as `GET /api/rooms HTTP/1.1`, followed by headers (for example `Host` and `Accept`). The JDK `HttpServer` dispatches that request to a bounded worker pool. The handler asks `MonitoringDataProvider` for a snapshot, converts it to escaped JSON, and sends a response status line (for example `HTTP/1.1 200 OK`), response headers such as `Content-Type: application/json; charset=utf-8`, and the JSON body.

The status code tells the browser how the request went: 200 is success, 400 means invalid input, 404 means no route/resource exists, 405 means that method is not supported, and 500 means a request failed unexpectedly. The dashboard fetches health, rooms, and alerts every two seconds, updates the page using text nodes (not HTML injection), and displays a retry banner if the server cannot be reached. Each server request is logged with its timestamp, HTTP method/path, status, client, and duration.

## Two-minute demo script

1. Start the Maven command above and point out the four printed URLs.
2. Open `http://localhost:8080/`. Point out the live UP badge, room telemetry and alert history.
3. Keep the page open until a room changes; its row briefly highlights. If an alert is generated, it appears newest-first.
4. Open `/api/rooms` and `/api/health` in another tab to show the raw JSON responses and response contract.
5. Stop the server to show the retry banner, then restart it to show the dashboard recovering on its next poll.

If you selected a non-default port, use the printed URL in place of port 8080.

## Live UDP + HTTP integration

The integrated entry point uses one `MonitoringState` instance for the UDP
receiver, multicast alert publisher, and HTTP provider. It does not use
`MockDataProvider`.

From Windows CMD:

```cmd
mvn -q clean compile
mvn -q exec:java -Dexec.mainClass=lk.ac.uom.campuspulse.CampusPulseMain
```

The integrated server prints the dashboard and API URLs. In two additional CMD
windows, start sensor clients with:

```cmd
mvn -q exec:java -Dexec.mainClass=lk.ac.uom.campuspulse.udp.UdpSender -Dexec.args="localhost 6001 1000"
mvn -q exec:java -Dexec.mainClass=lk.ac.uom.campuspulse.udp.UdpSender -Dexec.args="localhost 6001 1500"
```

The clients send real `SENSOR|ROOM|TEMP|VALUE|SEQUENCE` datagrams. Valid
packets update `/api/rooms`; a temperature at or above 35 C creates a warning
visible at `/api/alerts`. Occupancy is returned as `null` when the UDP packet
does not contain occupancy data; the dashboard displays it as unavailable.

The UDP receiver processes packets on the bounded concurrency pool and tracks
sequence numbers independently per sender and room. Older packets from the
same sender and room are ignored. Malformed packets are logged and do not
terminate the listener.

For multicast subscribers, use the existing commands in `docs/multicast.md`.
On Windows, `SO_REUSEPORT` is optional. The receiver uses `SO_REUSEADDR` and
falls back to the configured group membership when the operating system does
not support explicit interface binding.

## Connecting the shared core state

The current core package contains `core.Alert` and `core.AlertSeverity`, but does not yet expose a shared room-reading/state service. Therefore this module intentionally does not invent or couple to a nonexistent state API. Once the authoritative shared state service exists:

1. Add exactly one class in `lk.ac.uom.campuspulse.http`, named `CoreDataProviderAdapter`, implementing `MonitoringDataProvider`. Its constructor accepts the actual shared state service.
2. In `getRooms()`, take a thread-safe snapshot from that service and map each room to `RoomSnapshot(roomId, temperature, occupancyPercent, status, lastUpdated, sequence)`. Convert an occupancy count to a percentage in this adapter if that is how the shared service stores it; map temperature/rule state to `NORMAL`, `WARNING`, or `INCIDENT`.
3. In `getRecentAlerts(limit)`, copy the newest shared events first and map them to `AlertEvent`. The existing `core.Alert` maps `id`, `room`, `message`, and `timestamp`; map `AlertSeverity.WARNING` to `WARNING` and `AlertSeverity.CRITICAL` to `INCIDENT`. The current `Alert` record has no acknowledgement field, so use the shared TCP acknowledgement state when it becomes available; until then report `acknowledged=false`. Clamp the returned result to `limit`.
4. In `getHealth()`, report `UP`, elapsed server uptime, the current active room count, total/recent alert count as agreed by the group, and `Instant.now()`.
5. Start `new CampusHttpServer(new CoreDataProviderAdapter(sharedStateService))` in the central application instead of `MockDataProvider`. Keep the mock provider only for the standalone demo and close it when the demo exits.

The adapter is the only HTTP-module integration point: TCP/UDP/core modules should not need HTTP dependencies or changes. Take snapshots rather than exposing mutable shared collections.
