package com.elevators.hardware;

import com.elevators.algorithms.ElevatorAllocator;
import com.elevators.model.ContractModels.Building;
import com.elevators.model.ContractModels.BuildingMetadata;
import com.elevators.model.ContractModels.Elevator;
import com.elevators.model.ContractModels.ElevatorState;
import com.elevators.model.ContractModels.FloorList;
import com.elevators.model.ContractModels.FloorRange;
import com.elevators.model.ContractModels.Floors;
import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.ContractValidator;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Remote ESP32 Hardware Allocator (SPEC.md §9).
 *
 * Implements ElevatorAllocator over a WiFi TCP socket using newline-delimited JSON (NDJSON)
 * carrying the exact CONTRACT.md schemas:
 *   -> {"type":"CONFIG","payload":{...SimulationConfig...}}
 *   <- {"status":"OK"}
 *   -> {"type":"STATE","payload":{...ElevatorState...}}
 *   -> {"type":"REQUEST","payload":{...Request...}}
 *   <- {"request_id":"R1","elevator_id":"E1"}
 */
public class Esp32RemoteAllocator implements ElevatorAllocator, Closeable {

    public static final int DEFAULT_PORT = 5000;
    public static final int DEFAULT_TIMEOUT_MS = 3000;

    private final String host;
    private final int port;
    private final int timeoutMs;

    private SimulationConfig config;
    private Socket socket;
    private BufferedWriter writer;
    private BufferedReader reader;

    public Esp32RemoteAllocator(String host, int port) {
        this(host, port, DEFAULT_TIMEOUT_MS);
    }

    public Esp32RemoteAllocator(String host, int port, int timeoutMs) {
        this.host = Objects.requireNonNull(host, "host must not be null");
        this.port = port;
        this.timeoutMs = timeoutMs;
    }

    @Override
    public String getName() {
        return "ESP32 Remote (" + host + ":" + port + ")";
    }

    @Override
    public void initialize(SimulationConfig config) {
        ContractValidator.validateConfig(config);
        this.config = config;
        closeQuietly();

        try {
            socket = new Socket();
            socket.connect(new InetSocketAddress(host, port), timeoutMs);
            socket.setSoTimeout(timeoutMs);
            socket.setTcpNoDelay(true);
            writer = new BufferedWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8));
            reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));

            String configMsg = "{\"type\":\"CONFIG\",\"payload\":" + serializeConfig(config) + "}";
            sendLine(configMsg);

            String ack = reader.readLine();
            if (ack == null || !ack.contains("OK")) {
                throw new IOException("ESP32 did not acknowledge CONFIG (got: " + ack + ")");
            }
        } catch (IOException e) {
            closeQuietly();
            throw new RuntimeException("Failed to connect/initialize ESP32 at " + host + ":" + port
                    + " -> " + e.getMessage(), e);
        }
    }

    @Override
    public void onStateUpdate(ElevatorState state) {
        if (writer == null) return;
        try {
            String msg = "{\"type\":\"STATE\",\"payload\":" + serializeState(state) + "}";
            sendLine(msg);
        } catch (IOException e) {
            throw new RuntimeException("Failed to send ElevatorState to ESP32: " + e.getMessage(), e);
        }
    }

    @Override
    public Response allocate(Request request) {
        if (config == null || writer == null || reader == null) {
            throw new IllegalStateException("Esp32RemoteAllocator is not connected/initialized");
        }
        ContractValidator.validateRequest(request, config);
        try {
            String msg = "{\"type\":\"REQUEST\",\"payload\":" + serializeRequest(request) + "}";
            sendLine(msg);

            String respLine = reader.readLine();
            if (respLine == null) {
                throw new IOException("ESP32 closed connection while waiting for Response to " + request.requestId());
            }
            Response response = parseResponse(respLine);
            ContractValidator.validateResponse(response, request, config);
            return response;
        } catch (IOException e) {
            throw new RuntimeException("ESP32 communication failed on request "
                    + request.requestId() + ": " + e.getMessage(), e);
        }
    }

    private void sendLine(String line) throws IOException {
        writer.write(line);
        writer.write('\n');
        writer.flush();
    }

    @Override
    public void close() throws IOException {
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        socket = null;
        writer = null;
        reader = null;
    }

    private void closeQuietly() {
        try { close(); } catch (IOException ignored) {}
    }

    // ==================== ZERO-DEPENDENCY CONTRACT.md JSON SERIALIZERS ====================

    static String serializeConfig(SimulationConfig cfg) {
        Building b = cfg.building();
        StringBuilder sb = new StringBuilder(512);
        sb.append("{\"seed\":").append(cfg.seed()).append(",\"building\":{");
        sb.append("\"name\":\"").append(escape(b.name())).append("\"");
        if (b.address() != null) {
            sb.append(",\"address\":\"").append(escape(b.address())).append("\"");
        }
        sb.append(",\"floors\":").append(serializeFloors(b.floors()));
        if (b.metadata() != null) {
            sb.append(",\"metadata\":").append(serializeMetadata(b.metadata()));
        }
        sb.append(",\"elevators\":[");
        List<Elevator> elevs = b.elevators();
        for (int i = 0; i < elevs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(serializeElevator(elevs.get(i)));
        }
        sb.append("]}}");
        return sb.toString();
    }

    private static String serializeFloors(Floors floors) {
        if (floors instanceof FloorRange r) {
            return "{\"min\":" + r.min() + ",\"max\":" + r.max() + "}";
        } else if (floors instanceof FloorList l) {
            StringBuilder sb = new StringBuilder("[");
            List<Integer> list = l.floors();
            for (int i = 0; i < list.size(); i++) {
                if (i > 0) sb.append(',');
                sb.append(list.get(i));
            }
            return sb.append(']').toString();
        }
        throw new IllegalArgumentException("Unsupported Floors type: " + floors);
    }

    private static String serializeMetadata(BuildingMetadata m) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        if (m.buildingType() != null) {
            sb.append("\"building_type\":\"").append(m.buildingType().jsonValue()).append("\"");
            first = false;
        }
        if (m.lobbyFloor() != null) {
            if (!first) sb.append(',');
            sb.append("\"lobby_floor\":").append(m.lobbyFloor());
            first = false;
        }
        if (m.occupants() != null) {
            if (!first) sb.append(',');
            sb.append("\"occupants\":").append(m.occupants());
            first = false;
        }
        if (m.timezone() != null) {
            if (!first) sb.append(',');
            sb.append("\"timezone\":\"").append(escape(m.timezone())).append("\"");
            first = false;
        }
        if (m.notes() != null) {
            if (!first) sb.append(',');
            sb.append("\"notes\":\"").append(escape(m.notes())).append("\"");
        }
        return sb.append('}').toString();
    }

    private static String serializeElevator(Elevator e) {
        return String.format(Locale.US,
                "{\"id\":\"%s\",\"floors\":%s,\"initial_floor\":%d,\"max_weight_kg\":%.2f,"
                        + "\"max_persons\":%d,\"door_open_s\":%.3f,\"door_close_s\":%.3f,"
                        + "\"max_speed_floors_per_s\":%.3f,\"acceleration_floors_per_s2\":%.3f,"
                        + "\"boarding_time_s\":{\"mean\":%.3f,\"std\":%.3f,\"min\":%.3f}}",
                escape(e.id()), serializeFloors(e.floors()), e.initialFloor(),
                e.maxWeightKg(), e.maxPersons(), e.doorOpenS(), e.doorCloseS(),
                e.maxSpeedFloorsPerS(), e.accelerationFloorsPerS2(),
                e.boardingTimeS().mean(), e.boardingTimeS().std(), e.boardingTimeS().min());
    }

    static String serializeState(ElevatorState st) {
        StringBuilder sb = new StringBuilder(128);
        sb.append(String.format(Locale.US,
                "{\"elevator_id\":\"%s\",\"time_s\":%.3f,\"floor\":%d,\"queue\":[",
                escape(st.elevatorId()), st.timeS(), st.floor()));
        List<Integer> q = st.queue();
        for (int i = 0; i < q.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(q.get(i));
        }
        sb.append(']');
        if (st.persons() != null) sb.append(",\"persons\":").append(st.persons());
        if (st.loadKg() != null) sb.append(String.format(Locale.US, ",\"load_kg\":%.2f", st.loadKg()));
        return sb.append('}').toString();
    }

    static String serializeRequest(Request r) {
        return String.format(Locale.US,
                "{\"request_id\":\"%s\",\"time_s\":%.3f,\"src\":%d,\"dst\":%d}",
                escape(r.requestId()), r.timeS(), r.src(), r.dst());
    }

    static Response parseResponse(String json) {
        String reqId = extractJsonString(json, "request_id");
        String elevId = extractJsonString(json, "elevator_id");
        if (reqId == null || elevId == null) {
            throw new IllegalArgumentException("Invalid ESP32 Response JSON: " + json);
        }
        return new Response(reqId, elevId);
    }

    private static String extractJsonString(String json, String key) {
        String needle = "\"" + key + "\"";
        int idx = json.indexOf(needle);
        if (idx < 0) return null;
        int colon = json.indexOf(':', idx + needle.length());
        if (colon < 0) return null;
        int q1 = json.indexOf('"', colon + 1);
        if (q1 < 0) return null;
        int q2 = json.indexOf('"', q1 + 1);
        if (q2 < 0) return null;
        return json.substring(q1 + 1, q2);
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
