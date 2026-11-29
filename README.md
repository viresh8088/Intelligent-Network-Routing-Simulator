# NetOps Console — Network Routing Simulator

A premium Network Operations Center dashboard for building network topologies, comparing routing algorithms, simulating traffic and failures, and visualizing route performance.

The application uses **Java 17**, **Spring Boot 4**, **Spring Data JPA**, **MySQL**, and a vanilla **HTML/CSS/JavaScript** frontend. No frontend framework is required.

## Features

- Dark, responsive Network Operations Center dashboard
- Interactive SVG topology with curved and parallel edges
- Directed and undirected weighted graphs
- Six routing strategies, including Yen's K-shortest paths
- Traffic-aware costs, congestion visualization, and route animation
- Node/link failure simulation and automatic rerouting
- Route metrics: cost, hops, latency, bottleneck capacity, utilization, and execution time
- Five-algorithm comparison and ranked alternative paths
- Network health, traffic, latency, and performance analytics
- MySQL-backed saved networks and routing history
- Built-in demo scenarios and live monitoring console

## Routing Algorithms

| Algorithm | Best suited for |
|---|---|
| Dijkstra | Minimum-cost routing with non-negative edge costs |
| Breadth-First Search | Routes with the fewest hops |
| Bellman-Ford | Weighted routing with negative-cycle detection |
| A* Search | Heuristic-guided route exploration |
| Floyd-Warshall | All-pairs shortest-path computation |
| Yen's K-Shortest Paths | Ranked loop-free alternative routes |

Parallel edges are supported. Route metrics are calculated from the exact edge occurrence selected by the backend.

## Tech Stack

- Java 17
- Spring Boot 4
- Spring MVC and Bean Validation
- Spring Data JPA
- MySQL 8
- Maven Wrapper
- Vanilla JavaScript, SVG, and Canvas
- Font Awesome and Google Fonts

## Getting Started

### Prerequisites

- Java 17 or newer
- MySQL 8 or compatible
- Maven Wrapper included in the repository
- Node.js only for the optional frontend syntax check

### 1. Configure MySQL

Create the `routing_db` database or allow Hibernate to create it. Update the database credentials in:

```text
src/main/resources/application.properties
```

Example local configuration:

```properties
spring.datasource.url=jdbc:mysql://localhost:3306/routing_db?createDatabaseIfNotExist=true
spring.datasource.username=your_user
spring.datasource.password=your_password
spring.jpa.hibernate.ddl-auto=update
server.port=8082
```

Do not commit real database credentials.

### 2. Run the application

PowerShell:

```powershell
.\mvnw.cmd spring-boot:run
```

macOS/Linux:

```bash
./mvnw spring-boot:run
```

Open:

```text
http://localhost:8082
```

### 3. Build a runnable JAR

```powershell
.\mvnw.cmd clean package
java -jar target\routing-simulator-0.0.1-SNAPSHOT.jar
```

## Dashboard Workflow

1. Open **Network Builder** to add nodes, edges, or load an example topology.
2. Open **Network Topology** to inspect links and node states.
3. Use **Routing Algorithms** to select source, destination, algorithm, and traffic mode.
4. Run **Compare All Algorithms** or **Yen's K-Shortest Paths** for deeper analysis.
5. Use **Traffic Simulation**, **Network Monitoring**, and **Autopilot** to test congestion and failures.
6. Open **Analytics** to review health, utilization, latency, and execution-time charts.

## Traffic Cost Model

When traffic-aware routing is enabled:

```text
effective cost = base weight + traffic penalty + latency
```

| Traffic level | Penalty | Utilization |
|---|---:|---:|
| LOW | 0% | 15% |
| MEDIUM | 30% | 55% |
| HIGH | 80% | 85% |

## REST API

### Routing

| Method | Endpoint | Description |
|---|---|---|
| POST | `/api/routing/shortest-path` | Calculate one route |
| POST | `/api/routing/compare` | Compare the five single-path algorithms |
| POST | `/api/routing/k-shortest-paths/{k}` | Calculate up to `k` loop-free paths |
| POST | `/api/routing/analytics` | Return network health and performance metrics |
| POST | `/api/routing/monitor` | Run a monitoring and rerouting cycle |
| GET | `/api/routing/reroute-events` | List in-memory rerouting events |
| GET | `/api/routing/scenarios` | List built-in demo scenarios |

Example shortest-path request:

```json
{
  "nodes": ["A", "B", "C", "D"],
  "edges": [
    {
      "source": "A",
      "destination": "B",
      "weight": 4,
      "latency": 5,
      "capacity": 100,
      "trafficLevel": "LOW",
      "disabled": false
    },
    {
      "source": "B",
      "destination": "D",
      "weight": 3,
      "latency": 4,
      "capacity": 200,
      "trafficLevel": "MEDIUM",
      "disabled": false
    }
  ],
  "source": "A",
  "destination": "D",
  "algorithm": "DIJKSTRA",
  "directed": true,
  "useTraffic": true,
  "failedNodes": [],
  "failedEdges": []
}
```

Single-path algorithm values:

```text
DIJKSTRA
BFS
BELLMAN_FORD
A_STAR
FLOYD_WARSHALL
```

For Yen, use the same request body and call `/api/routing/k-shortest-paths/{k}` with `1 <= k <= 100`.

### Saved Networks and History

| Method | Endpoint | Description |
|---|---|---|
| POST | `/api/networks` | Save a network |
| GET | `/api/networks` | List saved networks |
| GET | `/api/networks/{id}` | Load a network |
| DELETE | `/api/networks/{id}` | Delete a network |
| GET | `/api/networks/history` | List routing history |
| DELETE | `/api/networks/history` | Clear routing history |
| DELETE | `/api/networks/history/{id}` | Delete one history record |

## Project Structure

```text
src/main/java/com/network/routingsimulator
├── controller
├── dto
├── entity
├── model
├── repository
└── service

src/main/resources
├── static
│   ├── index.html
│   ├── script.js
│   └── style.css
└── application.properties

src/test/java/com/network/routingsimulator
├── model
└── service
```

## Testing

Run the complete Maven suite:

```powershell
.\mvnw.cmd test
```

Run focused routing tests:

```powershell
.\mvnw.cmd "-Dtest=RoutingServiceTests,ParallelEdgeSelectionTests,MonitorServiceTests,YenKShortestTests" test
```

Check frontend JavaScript syntax:

```powershell
node --check src\main\resources\static\script.js
```

## Notes

- The offline browser fallback supports Dijkstra only. Yen and the other backend features require the Spring Boot server.
- Saved networks and routing history require MySQL.
- The checked-in database configuration is intended for local development.
- This project is intended for demonstration, portfolio, and educational use; production security hardening and deployment are not included.
