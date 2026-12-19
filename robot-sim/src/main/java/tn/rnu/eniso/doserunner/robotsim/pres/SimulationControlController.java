package tn.rnu.eniso.doserunner.robotsim.pres;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tn.rnu.eniso.doserunner.robotsim.bo.SimulatedRobot;
import tn.rnu.eniso.doserunner.robotsim.facade.SimulationFleet;

@RestController
@RequestMapping("/sim/robots")
@ConditionalOnProperty(name = "sim.control-enabled", havingValue = "true")
public class SimulationControlController {
    private final SimulationFleet fleet;

    public SimulationControlController(SimulationFleet fleet) { this.fleet = fleet; }

    @GetMapping("/{id}")
    public SimulatedRobot.Snapshot robot(@PathVariable String id) { return fleet.snapshot(id); }

    @PostMapping("/{id}/battery")
    public SimulatedRobot.Snapshot battery(@PathVariable String id, @RequestParam int level) {
        return fleet.setBattery(id, level);
    }
}
