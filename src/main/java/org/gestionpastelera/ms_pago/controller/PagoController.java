package org.gestionpastelera.ms_pago.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.gestionpastelera.ms_pago.dto.request.AnularPagoRequest;
import org.gestionpastelera.ms_pago.dto.request.PagoRequest;
import org.gestionpastelera.ms_pago.dto.response.PagoResponse;
import org.gestionpastelera.ms_pago.dto.response.ResumenCajaResponse;
import org.gestionpastelera.ms_pago.enums.MetodoPago;
import org.gestionpastelera.ms_pago.service.PagoService;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/v1/pagos")
@RequiredArgsConstructor
public class PagoController {

    private static final Set<String> STAFF_ROLES = Set.of(
            "ROLE_ADMIN", "ROLE_VENDEDOR_SUPERVISOR", "ROLE_VENDEDOR", "ROLE_CAJERO"
    );

    private final PagoService pagoService;

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR','CAJERO')")
    public ResponseEntity<List<PagoResponse>> listarPagos(
            @RequestParam(required = false) MetodoPago metodo
    ) {
        return ResponseEntity.ok(pagoService.listarPagos(metodo));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR','VENDEDOR','CAJERO','CLIENTE')")
    public ResponseEntity<PagoResponse> obtenerPorId(
            @PathVariable Long id,
            Authentication authentication
    ) {
        PagoResponse pago = pagoService.obtenerPagoPorId(id);
        validarPropietarioCliente(pago.getClienteRut(), authentication);
        return ResponseEntity.ok(pago);
    }

    @GetMapping("/venta/{ventaId}")
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR','VENDEDOR','CAJERO','CLIENTE')")
    public ResponseEntity<List<PagoResponse>> obtenerPorVentaId(
            @PathVariable Long ventaId,
            Authentication authentication
    ) {
        List<PagoResponse> pagos = pagoService.obtenerPagosPorVentaId(ventaId);
        if (isOnlyCliente(authentication)) {
            boolean perteneceAlCliente = !pagos.isEmpty() && pagos.stream()
                    .allMatch(p -> p.getClienteRut() != null && p.getClienteRut().equalsIgnoreCase(authentication.getName()));
            if (!perteneceAlCliente) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No tiene permisos para consultar pagos de esta venta");
            }
        }
        return ResponseEntity.ok(pagos);
    }

    @GetMapping("/comprobante/{numeroComprobante}")
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR','VENDEDOR','CAJERO','CLIENTE')")
    public ResponseEntity<PagoResponse> obtenerPorComprobante(
            @PathVariable String numeroComprobante,
            Authentication authentication
    ) {
        PagoResponse pago = pagoService.obtenerPagoPorComprobante(numeroComprobante);
        validarPropietarioCliente(pago.getClienteRut(), authentication);
        return ResponseEntity.ok(pago);
    }

    @GetMapping("/cliente/{rut}")
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR','VENDEDOR','CAJERO') or (hasRole('CLIENTE') and #rut.equalsIgnoreCase(authentication.name))")
    public ResponseEntity<List<PagoResponse>> obtenerPorCliente(@PathVariable String rut) {
        return ResponseEntity.ok(pagoService.obtenerPagosPorCliente(rut));
    }

    @PostMapping
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR','CAJERO')")
    public ResponseEntity<PagoResponse> crearPago(
            @Valid @RequestBody PagoRequest request,
            Authentication authentication
    ) {
        String cajeroRut = authentication != null ? authentication.getName() : "SISTEMA";
        PagoResponse response = pagoService.crearPago(request, cajeroRut);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PatchMapping("/{id}/anular")
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR')")
    public ResponseEntity<PagoResponse> anularPago(
            @PathVariable Long id,
            @Valid @RequestBody AnularPagoRequest request
    ) {
        return ResponseEntity.ok(pagoService.anularPago(id, request));
    }

    @GetMapping("/resumen")
    @PreAuthorize("hasAnyRole('ADMIN','VENDEDOR_SUPERVISOR')")
    public ResponseEntity<ResumenCajaResponse> obtenerResumenCaja(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fecha
    ) {
        return ResponseEntity.ok(pagoService.obtenerResumenCaja(fecha));
    }

    private boolean isOnlyCliente(Authentication authentication) {
        if (authentication == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .noneMatch(STAFF_ROLES::contains);
    }

    private void validarPropietarioCliente(String clienteRut, Authentication authentication) {
        if (isOnlyCliente(authentication)
                && (clienteRut == null || !clienteRut.equalsIgnoreCase(authentication.getName()))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "No tiene permisos para consultar pagos de otro cliente");
        }
    }
}
