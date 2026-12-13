/*
 * Smart Elevator Allocation System — ESP32 Firmware (Destination Control)
 *
 * Implements Algorithm 4 (Destination Control — exact kinematic marginal-cost optimization)
 * directly on the ESP32 microcontroller, communicating with the PC simulator over WiFi TCP
 * using newline-delimited JSON (NDJSON) matching CONTRACT.md.
 *
 * Setup in Arduino IDE:
 *   1. Install Board: "esp32" by Espressif Systems
 *   2. Install Library: "ArduinoJson" (v7.x) by Benoit Blanchon
 *   3. Set WIFI_SSID and WIFI_PASSWORD below
 *   4. Flash to ESP32 and open Serial Monitor at 115200 baud to read the ESP32's IP address
 *   5. Run launch.bat on PC -> choose Algorithm 5 (ESP32 Remote) -> enter the IP address
 */

#include <WiFi.h>
#include <ArduinoJson.h>
#include <math.h>
#include <vector>
#include <set>
#include <algorithm>

// ==================== USER WIFI CONFIGURATION ====================
const char* WIFI_SSID     = "Ariel-University";
const char* WIFI_PASSWORD = ""; // Leave empty for open WiFi
const uint16_t TCP_PORT   = 5000;
// =================================================================

static const double AVG_PASSENGER_KG      = 75.0;
static const double EXISTING_DELAY_WEIGHT = 1.0;
static const double ADJACENT_DST_BONUS_S  = 0.5;

struct ElevatorSpec {
    String id;
    std::set<int> floors;
    int initialFloor = 0;
    double maxWeightKg = 1000.0;
    int maxPersons = 10;
    double doorOpenS = 2.0;
    double doorCloseS = 2.0;
    double maxSpeed = 1.0;
    double accel = 0.5;
    double boardingMeanS = 1.0;

    bool serves(int src, int dst) const {
        return floors.count(src) > 0 && floors.count(dst) > 0;
    }
};

struct ActivePassenger {
    String requestId;
    int src;
    int dst;
    bool boarded;
};

struct DropoffPair {
    String requestId;
    double timeS;
};

struct ElevatorRuntime {
    ElevatorSpec spec;
    int floor = 0;
    int persons = 0;
    double loadKg = 0.0;
    int sweepDir = 0;
    std::vector<int> queue;
    std::vector<ActivePassenger> passengers;
};

std::vector<ElevatorRuntime> elevators;
WiFiServer server(TCP_PORT);

// ==================== KINEMATICS ====================

double travelTime(int fromFloor, int toFloor, const ElevatorSpec& e) {
    double d = fabs((double)(toFloor - fromFloor));
    if (d <= 0.0) return 0.0;
    double dCrit = (e.maxSpeed * e.maxSpeed) / e.accel;
    if (d <= dCrit) {
        return 2.0 * sqrt(d / e.accel);
    } else {
        return (d / e.maxSpeed) + (e.maxSpeed / e.accel);
    }
}

double nominalStopDuration(const ElevatorSpec& e, int activityCount) {
    return e.doorOpenS + e.doorCloseS + (double)(activityCount > 0 ? activityCount : 0) * e.boardingMeanS;
}

int signInt(int v) {
    return (v > 0) ? 1 : ((v < 0) ? -1 : 0);
}

// ==================== DESTINATION CONTROL ALGORITHM ====================

int pickNextLookStop(int curFloor, int dir, const std::set<int>& targets) {
    if (targets.count(curFloor) > 0) return curFloor;
    if (dir > 0) {
        auto it = targets.upper_bound(curFloor);
        if (it != targets.end()) return *it;
        return *targets.rbegin();
    } else if (dir < 0) {
        auto it = targets.lower_bound(curFloor);
        if (it != targets.begin()) return *(--it);
        return *targets.begin();
    } else {
        int bestFloor = *targets.begin();
        int bestDist = abs(bestFloor - curFloor);
        for (int f : targets) {
            int d = abs(f - curFloor);
            if (d < bestDist) {
                bestDist = d;
                bestFloor = f;
            }
        }
        return bestFloor;
    }
}

std::vector<DropoffPair> simulateTimeline(
        const ElevatorSpec& spec,
        int startFloor,
        int initialDir,
        std::vector<ActivePassenger> remaining) {

    std::vector<DropoffPair> dropoffs;
    if (remaining.empty()) return dropoffs;

    double t = 0.0;
    int curFloor = startFloor;
    int dir = initialDir;
    int maxSteps = (int)remaining.size() * 2 + 4;

    for (int step = 0; step < maxSteps && !remaining.empty(); step++) {
        std::set<int> targets;
        for (const auto& p : remaining) {
            targets.insert(p.boarded ? p.dst : p.src);
        }
        if (targets.empty()) break;

        int nextFloor = pickNextLookStop(curFloor, dir, targets);
        if (nextFloor != curFloor) {
            dir = signInt(nextFloor - curFloor);
            t += travelTime(curFloor, nextFloor, spec);
            curFloor = nextFloor;
        }

        double doorOpenTime = t + spec.doorOpenS;
        int activityCount = 0;

        // Alight boarded passengers with dst == curFloor
        std::vector<ActivePassenger> stillRemaining;
        stillRemaining.reserve(remaining.size());
        for (const auto& p : remaining) {
            if (p.boarded && p.dst == curFloor) {
                dropoffs.push_back({p.requestId, doorOpenTime});
                activityCount++;
            } else {
                stillRemaining.push_back(p);
            }
        }
        remaining = std::move(stillRemaining);

        // Board unboarded passengers with src == curFloor
        for (auto& p : remaining) {
            if (!p.boarded && p.src == curFloor) {
                p.boarded = true;
                activityCount++;
            }
        }

        t += nominalStopDuration(spec, activityCount);
    }

    return dropoffs;
}

double findDropoff(const std::vector<DropoffPair>& list, const String& reqId) {
    for (const auto& item : list) {
        if (item.requestId == reqId) return item.timeS;
    }
    return 0.0;
}

double evaluateMarginalCost(const ElevatorRuntime& elev, const String& reqId, int src, int dst) {
    auto before = simulateTimeline(elev.spec, elev.floor, elev.sweepDir, elev.passengers);

    std::vector<ActivePassenger> withNew = elev.passengers;
    withNew.push_back({reqId, src, dst, false});
    auto after = simulateTimeline(elev.spec, elev.floor, elev.sweepDir, withNew);

    double newTotal = findDropoff(after, reqId);
    double existingDelay = 0.0;
    for (const auto& p : elev.passengers) {
        double tb = findDropoff(before, p.requestId);
        double ta = findDropoff(after, p.requestId);
        if (ta > tb) existingDelay += (ta - tb);
    }

    double cost = newTotal + EXISTING_DELAY_WEIGHT * existingDelay;

    for (const auto& p : elev.passengers) {
        if (abs(p.dst - dst) <= 1) {
            cost = max(0.0, cost - ADJACENT_DST_BONUS_S);
            break;
        }
    }
    return cost;
}

bool hasCapacity(const ElevatorRuntime& elev) {
    int knownPersons = elev.persons > 0 ? elev.persons : (int)elev.passengers.size();
    if (knownPersons >= elev.spec.maxPersons) return false;
    if ((elev.loadKg + AVG_PASSENGER_KG) > elev.spec.maxWeightKg) return false;
    return true;
}

String allocateDestinationControl(const String& reqId, int src, int dst) {
    std::vector<int> reachable;
    std::vector<int> available;

    for (size_t i = 0; i < elevators.size(); i++) {
        if (!elevators[i].spec.serves(src, dst)) continue;
        reachable.push_back((int)i);
        if (hasCapacity(elevators[i])) {
            available.push_back((int)i);
        }
    }

    const std::vector<int>& candidates = available.empty() ? reachable : available;
    if (candidates.empty()) {
        return elevators.empty() ? "" : elevators[0].spec.id;
    }

    int bestIdx = candidates[0];
    double bestCost = 1e18;

    for (int idx : candidates) {
        double cost = evaluateMarginalCost(elevators[idx], reqId, src, dst);
        if (cost < bestCost - 1e-9 ||
            (fabs(cost - bestCost) <= 1e-9 &&
             elevators[idx].passengers.size() < elevators[bestIdx].passengers.size())) {
            bestIdx = idx;
            bestCost = cost;
        }
    }

    // Register passenger in chosen elevator's internal model
    ElevatorRuntime& chosen = elevators[bestIdx];
    chosen.passengers.push_back({reqId, src, dst, false});
    if (chosen.sweepDir == 0) {
        int dir = signInt(src - chosen.floor);
        if (dir == 0) dir = signInt(dst - src);
        chosen.sweepDir = dir;
    }

    return chosen.spec.id;
}

// ==================== PROTOCOL HANDLERS ====================

void parseFloorsField(JsonVariant floorsVar, std::set<int>& outFloors) {
    outFloors.clear();
    if (floorsVar.is<JsonObject>()) {
        int minF = floorsVar["min"] | 0;
        int maxF = floorsVar["max"] | 0;
        for (int f = minF; f <= maxF; f++) {
            outFloors.insert(f);
        }
    } else if (floorsVar.is<JsonArray>()) {
        for (JsonVariant v : floorsVar.as<JsonArray>()) {
            outFloors.insert(v.as<int>());
        }
    }
}

void handleConfigMessage(JsonObject payload, WiFiClient& client) {
    elevators.clear();
    JsonArray arr = payload["building"]["elevators"].as<JsonArray>();
    for (JsonObject eObj : arr) {
        ElevatorRuntime rt;
        rt.spec.id            = eObj["id"].as<String>();
        rt.spec.initialFloor  = eObj["initial_floor"] | 0;
        rt.spec.maxWeightKg   = eObj["max_weight_kg"] | 1000.0;
        rt.spec.maxPersons    = eObj["max_persons"] | 10;
        rt.spec.doorOpenS     = eObj["door_open_s"] | 2.0;
        rt.spec.doorCloseS    = eObj["door_close_s"] | 2.0;
        rt.spec.maxSpeed      = eObj["max_speed_floors_per_s"] | 1.0;
        rt.spec.accel         = eObj["acceleration_floors_per_s2"] | 0.5;
        rt.spec.boardingMeanS = eObj["boarding_time_s"]["mean"] | 1.0;
        parseFloorsField(eObj["floors"], rt.spec.floors);
        rt.floor = rt.spec.initialFloor;
        elevators.push_back(std::move(rt));
    }

    Serial.printf("[CONFIG] Loaded %u elevators for '%s'\n",
                  (unsigned)elevators.size(),
                  payload["building"]["name"] | "Unknown");
    client.println("{\"status\":\"OK\"}");
}

void handleStateMessage(JsonObject payload) {
    String id = payload["elevator_id"].as<String>();
    for (auto& rt : elevators) {
        if (rt.spec.id == id) {
            rt.floor = payload["floor"] | rt.floor;
            if (!payload["persons"].isNull()) rt.persons = payload["persons"].as<int>();
            if (!payload["load_kg"].isNull()) rt.loadKg = payload["load_kg"].as<double>();

            rt.queue.clear();
            std::set<int> qSet;
            for (JsonVariant v : payload["queue"].as<JsonArray>()) {
                int f = v.as<int>();
                rt.queue.push_back(f);
                qSet.insert(f);
            }

            if (rt.queue.empty()) {
                rt.sweepDir = 0;
                if (rt.persons == 0) rt.passengers.clear();
            } else {
                int dir = signInt(rt.queue[0] - rt.floor);
                if (dir != 0) rt.sweepDir = dir;
                rt.passengers.erase(
                    std::remove_if(rt.passengers.begin(), rt.passengers.end(),
                        [&](ActivePassenger& p) {
                            if (!p.boarded && (qSet.count(p.src) == 0 || p.src == rt.floor)) {
                                p.boarded = true;
                            }
                            return p.boarded && qSet.count(p.dst) == 0;
                        }),
                    rt.passengers.end());
            }
            break;
        }
    }
}

void handleRequestMessage(JsonObject payload, WiFiClient& client) {
    unsigned long t0 = micros();
    String reqId = payload["request_id"].as<String>();
    int src = payload["src"] | 0;
    int dst = payload["dst"] | 0;

    String elevId = allocateDestinationControl(reqId, src, dst);
    unsigned long elapsedUs = micros() - t0;

    JsonDocument respDoc;
    respDoc["request_id"] = reqId;
    respDoc["elevator_id"] = elevId;
    serializeJson(respDoc, client);
    client.println();

    Serial.printf("[REQUEST] %s (%d -> %d) => %s (%lu us)\n",
                  reqId.c_str(), src, dst, elevId.c_str(), elapsedUs);
}

// ==================== ARDUINO SETUP & LOOP ====================

void setup() {
    Serial.begin(115200);
    delay(400);
    Serial.println("\n=== Smart Elevator ESP32 Allocator (Destination Control) ===");
    Serial.printf("Connecting to WiFi '%s'...", WIFI_SSID);

    WiFi.mode(WIFI_STA);
    if (strlen(WIFI_PASSWORD) == 0) {
        WiFi.begin(WIFI_SSID);          // Open WiFi (no password)
    } else {
        WiFi.begin(WIFI_SSID, WIFI_PASSWORD);
    }
    while (WiFi.status() != WL_CONNECTED) {
        delay(400);
        Serial.print(".");
    }

    Serial.println("\nWiFi connected!");
    Serial.print("ESP32 IP Address: ");
    Serial.println(WiFi.localIP());
    Serial.printf("TCP Server listening on port %u\n", TCP_PORT);
    server.begin();
}

void loop() {
    static unsigned long lastIpPrint = 0;
    WiFiClient client = server.available();
    if (!client) {
        if (millis() - lastIpPrint >= 5000) {
            lastIpPrint = millis();
            Serial.print("[READY] ESP32 IP Address: ");
            Serial.print(WiFi.localIP());
            Serial.printf(" | TCP Port: %u (waiting for PC simulator...)\n", TCP_PORT);
        }
        delay(5);
        return;
    }

    Serial.print("PC Simulator connected from ");
    Serial.println(client.remoteIP());
    client.setNoDelay(true);

    while (client.connected()) {
        if (!client.available()) {
            delay(1);
            continue;
        }
        String line = client.readStringUntil('\n');
        line.trim();
        if (line.isEmpty()) continue;

        JsonDocument doc;
        DeserializationError err = deserializeJson(doc, line);
        if (err) {
            Serial.printf("[ERROR] JSON parse failed: %s\n", err.c_str());
            continue;
        }

        String type = doc["type"].as<String>();
        JsonObject payload = doc["payload"].as<JsonObject>();

        if (type == "CONFIG") {
            handleConfigMessage(payload, client);
        } else if (type == "STATE") {
            handleStateMessage(payload);
        } else if (type == "REQUEST") {
            handleRequestMessage(payload, client);
        }
    }

    client.stop();
    Serial.println("PC Simulator disconnected.");
}
