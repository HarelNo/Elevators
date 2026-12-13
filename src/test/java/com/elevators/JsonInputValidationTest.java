package com.elevators;

import com.elevators.model.ContractModels.Request;
import com.elevators.model.ContractModels.Response;
import com.elevators.model.ContractModels.SimulationConfig;
import com.elevators.model.ContractValidator;
import com.elevators.sim.BuildingSimulator.ContractJsonParser;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static com.elevators.TestSupport.assertEquals;
import static com.elevators.TestSupport.assertThrows;
import static com.elevators.TestSupport.assertTrue;

/**
 * Verifies strict JSON input validation against CONTRACT.md using concrete JSON files:
 * - Valid config: config/example.config.json
 * - 16 dedicated invalid JSON files under config/invalid/ (1 per schema/semantic failure test)
 * - Request (Rule 6) & Response (Rule 8) semantic validation
 */
public class JsonInputValidationTest {

    private static final Path INVALID_DIR = Path.of("config/invalid");

    private static void assertInvalidConfigFile(String filename, String expectedErrorSubstring) {
        Path path = INVALID_DIR.resolve(filename);
        assertTrue(Files.exists(path), "Missing invalid test fixture: " + path);
        assertThrows(IllegalArgumentException.class, () -> {
            try {
                String json = Files.readString(path, StandardCharsets.UTF_8);
                ContractJsonParser.parseSimulationConfig(json);
            } catch (IllegalArgumentException e) {
                if (expectedErrorSubstring != null && !e.getMessage().toLowerCase().contains(expectedErrorSubstring.toLowerCase())) {
                    throw new AssertionError("Expected error containing '" + expectedErrorSubstring
                            + "' for " + filename + ", but got: " + e.getMessage());
                }
                throw e;
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }, "Should reject " + filename);
    }

    public static TestSupport runAll() {
        TestSupport t = new TestSupport("JsonInputValidationTest");
        System.out.println("=== Running JsonInputValidationTest ===");

        // Valid config file
        t.test("Valid: parses config/example.config.json cleanly", () -> {
            try {
                String json = Files.readString(Path.of("config/example.config.json"), StandardCharsets.UTF_8);
                SimulationConfig cfg = ContractJsonParser.parseSimulationConfig(json);
                assertEquals(42, cfg.seed(), "seed");
                assertEquals("Ariel Tower", cfg.building().name(), "building name");
                assertEquals(23, cfg.building().floors().count(), "building floor count (-2..20)");
                assertEquals(2, cfg.building().elevators().size(), "elevator count");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        // 16 concrete invalid JSON files (one per schema/semantic rule)
        t.test("Invalid file [unknown_root_property.config.json]: rejects extra root key", () ->
                assertInvalidConfigFile("unknown_root_property.config.json", "additionalProperties"));

        t.test("Invalid file [unknown_building_property.config.json]: rejects extra Building key", () ->
                assertInvalidConfigFile("unknown_building_property.config.json", "additionalProperties"));

        t.test("Invalid file [unknown_metadata_property.config.json]: rejects extra BuildingMetadata key", () ->
                assertInvalidConfigFile("unknown_metadata_property.config.json", "additionalProperties"));

        t.test("Invalid file [unknown_elevator_property.config.json]: rejects extra Elevator key", () ->
                assertInvalidConfigFile("unknown_elevator_property.config.json", "additionalProperties"));

        t.test("Invalid file [unknown_boarding_time_property.config.json]: rejects extra boarding_time_s key", () ->
                assertInvalidConfigFile("unknown_boarding_time_property.config.json", "additionalProperties"));

        t.test("Invalid file [missing_seed.config.json]: rejects missing required seed", () ->
                assertInvalidConfigFile("missing_seed.config.json", "seed"));

        t.test("Invalid file [invalid_building_type.config.json]: rejects invalid building_type enum", () ->
                assertInvalidConfigFile("invalid_building_type.config.json", "building_type"));

        t.test("Invalid file [duplicate_floor_list.config.json]: rejects duplicate floors in FloorList", () ->
                assertInvalidConfigFile("duplicate_floor_list.config.json", "duplicate"));

        t.test("Invalid file [empty_floor_list.config.json]: rejects empty FloorList", () ->
                assertInvalidConfigFile("empty_floor_list.config.json", "at least one"));

        t.test("Invalid file [malformed_syntax.config.json]: rejects malformed/truncated JSON", () ->
                assertInvalidConfigFile("malformed_syntax.config.json", null));

        t.test("Invalid file [rule1_duplicate_elevator_id.config.json]: Rule 1 duplicate elevator IDs", () ->
                assertInvalidConfigFile("rule1_duplicate_elevator_id.config.json", "Rule 1"));

        t.test("Invalid file [rule2_elevator_floor_out_of_bounds.config.json]: Rule 2 elevator floor outside building", () ->
                assertInvalidConfigFile("rule2_elevator_floor_out_of_bounds.config.json", "Rule 2"));

        t.test("Invalid file [rule3_initial_floor_not_served.config.json]: Rule 3 initial_floor not served", () ->
                assertInvalidConfigFile("rule3_initial_floor_not_served.config.json", "Rule 3"));

        t.test("Invalid file [rule4_floor_range_max_lt_min.config.json]: Rule 4 FloorRange max < min", () ->
                assertInvalidConfigFile("rule4_floor_range_max_lt_min.config.json", "max >= min"));

        t.test("Invalid file [rule5_boarding_min_gt_mean.config.json]: Rule 5 boarding_time_s min > mean", () ->
                assertInvalidConfigFile("rule5_boarding_min_gt_mean.config.json", "min must be <= mean"));

        t.test("Invalid file [rule7_lobby_floor_out_of_bounds.config.json]: Rule 7 lobby_floor outside building", () ->
                assertInvalidConfigFile("rule7_lobby_floor_out_of_bounds.config.json", "Rule 7"));

        // Request & Response semantic rules (Rules 6 & 8)
        t.test("Rule 6: rejects Request with src == dst or unreachable pair", () -> {
            try {
                String json = Files.readString(Path.of("config/example.config.json"), StandardCharsets.UTF_8);
                SimulationConfig ariel = ContractJsonParser.parseSimulationConfig(json);
                assertThrows(IllegalArgumentException.class,
                        () -> ContractValidator.validateRequest(new Request("R1", 1.0, 4, 4), ariel),
                        "Rule 6 must reject src == dst");
                assertThrows(IllegalArgumentException.class,
                        () -> ContractValidator.validateRequest(new Request("R2", 1.0, 0, 99), ariel),
                        "Rule 6 must reject unreachable floor");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        t.test("Rule 8: rejects Response with unknown or non-serving elevator", () -> {
            try {
                String json = Files.readString(Path.of("config/example.config.json"), StandardCharsets.UTF_8);
                SimulationConfig ariel = ContractJsonParser.parseSimulationConfig(json);
                Request req = new Request("R1", 1.0, 0, 5); // E2 does NOT serve floor 5
                assertThrows(IllegalArgumentException.class,
                        () -> ContractValidator.validateResponse(new Response("R1", "E2"), req, ariel),
                        "Rule 8 must reject elevator not serving dst");
                assertThrows(IllegalArgumentException.class,
                        () -> ContractValidator.validateResponse(new Response("R1", "E99"), req, ariel),
                        "Rule 8 must reject unknown elevator_id");
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });

        t.summary();
        return t;
    }

    public static void main(String[] args) {
        if (runAll().getFailed() > 0) System.exit(1);
    }
}
