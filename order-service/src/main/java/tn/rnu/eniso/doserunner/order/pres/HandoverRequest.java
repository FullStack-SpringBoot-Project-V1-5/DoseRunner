package tn.rnu.eniso.doserunner.order.pres;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record HandoverRequest(@NotBlank @Size(max = 64) String robotId) {
}
