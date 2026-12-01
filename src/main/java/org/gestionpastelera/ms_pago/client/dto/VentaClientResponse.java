package org.gestionpastelera.ms_pago.client.dto;

import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class VentaClientResponse {
    private Long id;
    private LocalDateTime fechaVenta;
    private String clienteRut;
    private String clienteNombre;
    private String vendedorRut;
    private BigDecimal totalVenta;
    private String estadoVenta;
    private List<DetalleVentaClientResponse> items;
}
