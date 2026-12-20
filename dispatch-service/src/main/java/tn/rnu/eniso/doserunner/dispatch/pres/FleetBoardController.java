package tn.rnu.eniso.doserunner.dispatch.pres;

import org.springframework.security.access.prepost.PreAuthorize;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import tn.rnu.eniso.doserunner.dispatch.facade.FleetBoardFacade;
import tn.rnu.eniso.doserunner.dispatch.facade.DlqBoardFacade;

@Controller
@PreAuthorize("hasAnyRole('OPERATOR', 'PHARMACIST')")
public class FleetBoardController {
    private final FleetBoardFacade fleet;
    private final DlqBoardFacade dlq;

    public FleetBoardController(FleetBoardFacade fleet, DlqBoardFacade dlq) {
        this.fleet = fleet;
        this.dlq = dlq;
    }

    @GetMapping("/ui/fleet")
    public String fleet(Model model, HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        model.addAttribute("fleet", fleet.snapshot());
        model.addAttribute("dlq", dlq.snapshot());
        return "fleet";
    }
}
