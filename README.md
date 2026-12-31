# Shirube（標）: emergency command map with evacuation routes that adapt to closed roads

A Japanese-language system for a city's disaster headquarters and the organisations that work with it. One
map shows flood and earthquake hazards, shelters with their occupancy, closed roads, incidents and crews. Its
core is the road network: when bridges close or streets flood, it finds other ways to a shelter, shows who
can no longer be reached, and works out whether there is a place for everybody.

![The headquarters' screen during the flood exercise](docs/desk.jpg)

The city ("汐浜市"), its people and all hazard data are **invented and computed** by `gis/make_city.py`; the
name of the city and the figures describe no real place. The system runs locally on `localhost` and is not
deployed anywhere. It is a portfolio project and must not be used for real evacuations.

## What it does

| Area | What happens |
|---|---|
| Map | A tilted 3D map with terrain and 12,909 buildings. Ten layers can be switched, among them the density of damage and which roads are passable. Flood of planned size, largest flood, and earthquake intensity as hazard maps. |
| Incidents | A queue by urgency. For each incident the free crews are listed with the travel time **over the roads that are open now**, and how far they must go on by boat or on foot when the place is flooded. |
| Damage reports | From the desk or the phone. Similar reports within 250 m are pointed out; a report becomes an incident, joins one, or closes the nearest road. |
| Shelters | Registered on the map. The site is checked at once against flood depth, steep slopes and shaking. Occupancy, equipment and opening status. |
| Closures | A click selects the road section. All routes, crews and cut-off areas are recalculated. |
| Evacuation orders | Drawn on the map or chosen by town, optionally only the part that floods. Residents, over-65s, buildings and shelters inside are counted before the order is issued. |
| Sharing | Messages, requests and decisions between six organisations, with who has confirmed them. Changes reach every screen over a WebSocket. GeoJSON export for other systems. A log of who did what and when. |
| Exercises | Flood and earthquake scenarios and a rush of reports, started and ended from the desk. |

Six roles see the same picture and may change only what is theirs: the road office cannot order an
evacuation, and only the headquarters starts an exercise.

## Alternative routes: how it works

`server/src/main/kotlin/jp/shirube/route`

1. **Cost of a road.** The network has 1,838 junctions and 3,174 sections (484 km, 15 bridges, 21 underpasses). PostGIS stores the
   worst flood depth, shaking and slope along each. Deeper than 0.5 m stops walkers and 0.3 m stops cars.
   Shallow water, narrow streets in an earthquake and steep slopes slow people down and weigh extra, so a
   longer dry way is preferred to a short wet one.
2. **Best way.** A* over that network, to one shelter or to the nearest that is open, safe and has room.
3. **Ways that really differ.** The roads already used are made less attractive and the search runs again. A way
   is kept only if at most 60 % of it repeats an earlier one and it is not out of proportion. The
   usual shortest way is shown as a dotted line, with the closed or flooded places on it.
4. **What if.** Roads can be closed on trial, without any record. The answer shows the new routes, the
   residents who would be cut off for vehicles, and the districts whose way to a shelter gets longer.
5. **A place for everybody.** People from the evacuation areas are assigned to shelters by a minimum-cost flow over
   travel time and free places. If the places are not enough, the number that is missing is shown.

A route takes a few milliseconds and a full trial about 80 ms on the development machine.

## How the brief's suggested tools map to this build

| Suggested | Here |
|---|---|
| Kotlin + Ktor | Kotlin 2.5, Ktor 3.6 (CIO), JDBC with HikariCP. Routing is written here, not taken from a library |
| PostgreSQL + PostGIS | PostgreSQL 16, PostGIS 3.4: hazards along roads, population inside a drawn area, nearest road |
| GeoServer | GeoServer 3.0 publishes ten layers as vector and raster tiles from a read-only role. The app passes the tiles on, so GeoServer itself is not exposed |
| MapLibre GL JS | MapLibre GL JS 6 with React 19 and TypeScript |
| GDAL | Hillshade, reprojection, contours, hazard zones from rasters, cloud-optimised GeoTIFF, loading |
| Android + Kotlin | Jetpack Compose app. Built as an APK and tested on Robolectric; **it has not run on a phone or an emulator** |
| Docker | **Not used.** The services run as local processes started by the scripts |

Crews move along their real routes, but their position is simulated, at 12 times real speed; there is no GPS.

## The phone app

<img src="mobile/screens/1-home.png" width="190" alt="Current orders and the nearest shelter"> <img src="mobile/screens/2-shelters.png" width="190" alt="Shelters with free places"> <img src="mobile/screens/3-route.png" width="190" alt="Two routes to a shelter"> <img src="mobile/screens/4-report.png" width="190" alt="Reporting damage"> <img src="mobile/screens/5-waiting.png" width="190" alt="A report waiting for the network">

Drawn by the tests, with test data. A report is written to the phone first and sent afterwards. Without a network it waits, also
after a restart, and Android sends it when a network is back. Its key never changes, so a report whose
confirmation got lost is not stored twice.

## Structure

```
gis/        make_city.py (terrain, floods, roads, buildings), build.sh (GDAL)
db/         schema and loading
geoserver/  layers and styles, set up over its REST interface
server/     Ktor: routing, API, live updates; also serves the web app
web/        React and MapLibre
mobile/     Android app, its own Gradle build
scripts/
```

## Run it

Needs JDK 21, Node.js 22+, PostgreSQL 16 with PostGIS 3, GDAL 3.8 with Python and NumPy, GeoServer 3 with the vector
tiles extension, and the Android SDK (platform 36) for the app only. `scripts/env.sh` looks for them on `PATH` and in
`~/.local/opt`, or set `PG_BIN`, `GDAL_BIN`, `GEOSERVER_HOME`, `JAVA_HOME`, `ANDROID_HOME`.

```bash
npm --prefix web ci
scripts/build.sh              # web app and server
scripts/services.sh start db  # PostgreSQL; no root needed
scripts/services.sh new-db    # an empty database: deletes what is in it
gis/build.sh                  # makes the city and loads it
scripts/services.sh start     # GeoServer; the first start sets it up
scripts/app.sh seed           # logins, shelters, crews
scripts/app.sh start          # http://localhost:8024
```

Logins: `honbu` (headquarters), `shobo` (fire), `keisatsu` (police), `hinan` (shelters), `doro` (roads), `dantai`
(volunteers), all with the password `shirube-demo`. These are demo accounts: set `SHIRUBE_DEMO_PASSWORD` before
seeding to choose another password. `scripts/app.sh stop` and `scripts/services.sh stop` end everything.

Everything listens on 127.0.0.1 only, and the server refuses other host names. For the Android emulator,
start it with `SHIRUBE_HOSTS` including `10.0.2.2`, and build the app with `scripts/mobile.sh apk`.

## Tests

```bash
scripts/check.sh            # everything; or one part: server, web, mobile, e2e
```

- 21 server tests: routing (closed bridges, alternatives that differ, cut-off areas, assignment to shelters) and
  the API on a real PostGIS database with rights, parallel changes and repeated reports.
- 8 web unit tests (Vitest) and the TypeScript check.
- 9 Android tests: the outbox with lost connections and lost answers, the screens on Robolectric, and the app's
  client against the running server.
- 6 browser tests (Playwright) with their own database, two of them with two organisations at once.

Map data and hazards: computed by this project. No real map, weather or population data is included.
