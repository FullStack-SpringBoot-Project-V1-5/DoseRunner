package tn.rnu.eniso.doserunner.dispatch.pres;

import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tn.rnu.eniso.doserunner.dispatch.facade.DlqBoardFacade;
import tn.rnu.eniso.doserunner.dispatch.facade.FleetBoardFacade;

@RestController
@RequestMapping("/fleet")
public class FleetController {
    private final FleetBoardFacade fleet;
    private final DlqBoardFacade dlq;

    public FleetController(FleetBoardFacade fleet, DlqBoardFacade dlq) {
        this.fleet = fleet; this.dlq = dlq;
    }

    @GetMapping("/robots")
    @PreAuthorize("hasAnyRole('OPERATOR', 'PHARMACIST')")
    public List<FleetBoardFacade.RobotRow> robots() { return fleet.snapshot().robots(); }

    @GetMapping("/missions")
    @PreAuthorize("hasRole('OPERATOR')")
    public List<FleetBoardFacade.MissionRow> activeMissions() { return fleet.snapshot().missions(); }

    @GetMapping("/dlq")
    @PreAuthorize("hasRole('OPERATOR')")
    public DlqBoardFacade.Snapshot dlq() { return dlq.snapshot(); }
}
