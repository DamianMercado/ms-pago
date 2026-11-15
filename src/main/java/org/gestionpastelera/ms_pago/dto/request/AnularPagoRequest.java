package org.gestionpastelera.ms_pago.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.*;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AnularPagoRequest {

    @NotBlank(message = "El motivo de la anulación es obligatorio")
    @Size(max = 255, message = "El motivo de la anulación no puede superar los 255 caracteres")
    private String motivo;
}
