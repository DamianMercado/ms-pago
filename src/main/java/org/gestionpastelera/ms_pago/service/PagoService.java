package org.gestionpastelera.ms_pago.service;

import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.gestionpastelera.ms_pago.client.VentaClient;
import org.gestionpastelera.ms_pago.client.dto.ActualizarEstadoVentaClientRequest;
import org.gestionpastelera.ms_pago.client.dto.DetalleVentaClientResponse;
import org.gestionpastelera.ms_pago.client.dto.VentaClientResponse;
import org.gestionpastelera.ms_pago.dto.request.AnularPagoRequest;
import org.gestionpastelera.ms_pago.dto.request.PagoRequest;
import org.gestionpastelera.ms_pago.dto.response.PagoResponse;
import org.gestionpastelera.ms_pago.dto.response.ResumenCajaResponse;
import org.gestionpastelera.ms_pago.enums.EstadoPago;
import org.gestionpastelera.ms_pago.enums.MetodoPago;
import org.gestionpastelera.ms_pago.event.SqsEventPublisher;
import org.gestionpastelera.ms_pago.mapper.PagoMapper;
import org.gestionpastelera.ms_pago.model.Pago;
import org.gestionpastelera.ms_pago.repository.PagoRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
@Slf4j
public class PagoService {

    private final PagoRepository pagoRepository;
    private final PagoMapper pagoMapper;
    private final VentaClient ventaClient;
    private final TransactionTemplate transactionTemplate;
    private final SqsEventPublisher sqsEventPublisher;

    private static final Pattern MESSAGE_PATTERN = Pattern.compile("\"message\"\\s*:\\s*\"([^\"]*)\"");

    @Transactional(readOnly = true)
    public List<PagoResponse> listarPagos(MetodoPago metodo) {
        List<Pago> pagos;
        if (metodo != null) {
            pagos = pagoRepository.findByMetodoPago(metodo);
        } else {
            pagos = pagoRepository.findAll();
        }
        return pagoMapper.toResponseList(pagos);
    }

    @Transactional(readOnly = true)
    public PagoResponse obtenerPagoPorId(Long id) {
        Pago pago = pagoRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No se encontró el pago con ID: " + id));
        return pagoMapper.toResponse(pago);
    }

    @Transactional(readOnly = true)
    public List<PagoResponse> obtenerPagosPorVentaId(Long ventaId) {
        List<Pago> pagos = pagoRepository.findByVentaId(ventaId);
        return pagoMapper.toResponseList(pagos);
    }

    @Transactional(readOnly = true)
    public PagoResponse obtenerPagoPorComprobante(String numeroComprobante) {
        Pago pago = pagoRepository.findByNumeroComprobante(numeroComprobante)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No se encontró el pago con comprobante: " + numeroComprobante));
        return pagoMapper.toResponse(pago);
    }

    @Transactional(readOnly = true)
    public List<PagoResponse> obtenerPagosPorCliente(String clienteRut) {
        List<Pago> pagos = pagoRepository.findByClienteRutOrderByFechaPagoDesc(clienteRut.trim().toUpperCase());
        return pagoMapper.toResponseList(pagos);
    }

    public PagoResponse crearPago(PagoRequest request, String cajeroRut) {
        // Consultar venta en ms-venta
        VentaClientResponse venta;
        try {
            venta = ventaClient.obtenerVentaPorId(request.getVentaId());
        } catch (FeignException e) {
            throw translateFeignException(e, "consultar venta");
        }

        if (venta == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No se encontró la venta con ID: " + request.getVentaId());
        }

        if (!"PENDIENTE_PAGO".equalsIgnoreCase(venta.getEstadoVenta())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, String.format(
                    "Solo se pueden registrar pagos para ventas en estado PENDIENTE_PAGO. El estado actual de la venta #%d es %s",
                    request.getVentaId(), venta.getEstadoVenta()
            ));
        }

        if (request.getMonto().compareTo(venta.getTotalVenta()) != 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, String.format(
                    "El monto pagado ($%s) no coincide con el total requerido de la venta ($%s)",
                    request.getMonto(), venta.getTotalVenta()
            ));
        }

        // TX1: Registrar pago de forma atómica (uq_pago_venta_activa evita doble pago concurrente)
        PagoResponse pagoResponse;
        try {
            pagoResponse = transactionTemplate.execute(status -> {
                if (pagoRepository.existsByVentaIdAndEstadoPago(request.getVentaId(), EstadoPago.PAGADO)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya existe un pago completado para la venta #" + request.getVentaId());
                }

                String fechaStr = LocalDate.now().format(DateTimeFormatter.ofPattern("yyyyMMdd"));
                String numeroComprobante;
                do {
                    String uuidStr = UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase();
                    numeroComprobante = "CMP-" + fechaStr + "-" + uuidStr;
                } while (pagoRepository.findByNumeroComprobante(numeroComprobante).isPresent());

                Pago pago = Pago.builder()
                        .ventaId(request.getVentaId())
                        .ventaIdActiva(request.getVentaId())
                        .clienteRut(venta.getClienteRut())
                        .clienteNombre(venta.getClienteNombre())
                        .monto(request.getMonto())
                        .metodoPago(request.getMetodoPago())
                        .estadoPago(EstadoPago.PAGADO)
                        .numeroComprobante(numeroComprobante)
                        .cajeroRut(cajeroRut)
                        .fechaPago(LocalDateTime.now())
                        .notas(request.getNotas() != null ? request.getNotas().trim() : null)
                        .build();

                Pago pagoGuardado = pagoRepository.save(pago);
                return pagoMapper.toResponse(pagoGuardado);
            });
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya existe un pago completado para la venta #" + request.getVentaId());
        }

        if (pagoResponse == null) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "No se pudo registrar el pago");
        }

        // Actualizar venta fuera de la transacción JPA con compensación si falla
        try {
            ventaClient.actualizarEstadoVenta(
                    request.getVentaId(),
                    ActualizarEstadoVentaClientRequest.builder().estado("PAGADA").build()
            );
        } catch (FeignException e) {
            compensarPagoFallido(pagoResponse.getId());
            throw translateFeignException(e, "actualizar estado de venta");
        } catch (RuntimeException e) {
            compensarPagoFallido(pagoResponse.getId());
            throw e;
        }

        log.info("Pago #{} registrado exitosamente para la venta #{} con comprobante {}",
                pagoResponse.getId(), request.getVentaId(), pagoResponse.getNumeroComprobante());

        List<Map<String, Object>> itemsResumen = new ArrayList<>();
        if (venta.getItems() != null) {
            for (DetalleVentaClientResponse det : venta.getItems()) {
                Map<String, Object> itemMap = new LinkedHashMap<>();
                itemMap.put("codigoPastel", det.getCodigoPastel());
                itemMap.put("nombrePastel", det.getNombrePastel());
                itemMap.put("cantidad", det.getCantidad());
                itemMap.put("precioUnitario", det.getPrecioUnitario());
                itemMap.put("subtotal", det.getSubtotal());
                itemsResumen.add(itemMap);
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("pagoId", pagoResponse.getId());
        payload.put("ventaId", pagoResponse.getVentaId());
        payload.put("numeroComprobante", pagoResponse.getNumeroComprobante());
        payload.put("clienteRut", pagoResponse.getClienteRut());
        payload.put("clienteNombre", pagoResponse.getClienteNombre());
        payload.put("vendedorRut", venta.getVendedorRut() != null ? venta.getVendedorRut() : "SISTEMA");
        payload.put("cajeroRut", cajeroRut);
        payload.put("totalVenta", venta.getTotalVenta());
        payload.put("monto", pagoResponse.getMonto());
        payload.put("metodoPago", pagoResponse.getMetodoPago() != null ? pagoResponse.getMetodoPago().name() : "");
        payload.put("fechaVenta", venta.getFechaVenta() != null ? venta.getFechaVenta().toString() : "");
        payload.put("fechaPago", pagoResponse.getFechaPago() != null ? pagoResponse.getFechaPago().toString() : LocalDateTime.now().toString());
        payload.put("cantidadItems", itemsResumen.size());
        payload.put("items", itemsResumen);
        if (pagoResponse.getNotas() != null) {
            payload.put("notas", pagoResponse.getNotas());
        }
        sqsEventPublisher.publicarEvento("VENTA_PAGADA", payload);

        return pagoResponse;
    }

    private void compensarPagoFallido(Long pagoId) {
        try {
            transactionTemplate.executeWithoutResult(status -> pagoRepository.findByIdConLock(pagoId).ifPresent(p -> {
                p.setEstadoPago(EstadoPago.ANULADO);
                p.setVentaIdActiva(null);
                p.setFechaAnulacion(LocalDateTime.now());
                p.setMotivoAnulacion("Rollback automático por error al sincronizar venta");
                pagoRepository.save(p);
            }));
            log.warn("Compensación ejecutada: pago #{} revertido tras fallo al actualizar venta", pagoId);
        } catch (Exception ex) {
            log.error("Error al compensar pago #{}: {}", pagoId, ex.getMessage(), ex);
        }
    }

    @Transactional
    public PagoResponse anularPago(Long id, AnularPagoRequest request) {
        Pago pago = pagoRepository.findByIdConLock(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No se encontró el pago con ID: " + id));

        if (pago.getEstadoPago() == EstadoPago.ANULADO) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "El pago #" + id + " ya se encuentra ANULADO");
        }

        pago.setEstadoPago(EstadoPago.ANULADO);
        pago.setVentaIdActiva(null);
        pago.setFechaAnulacion(LocalDateTime.now());
        pago.setMotivoAnulacion(request.getMotivo().trim());

        Pago pagoActualizado = pagoRepository.save(pago);

        // Revertir estado de venta
        try {
            ventaClient.actualizarEstadoVenta(
                    pago.getVentaId(),
                    ActualizarEstadoVentaClientRequest.builder().estado("PENDIENTE_PAGO").build()
            );
        } catch (FeignException e) {
            throw translateFeignException(e, "revertir estado de venta tras anulación");
        }

        log.info("Pago #{} anulado con éxito por motivo: {}", id, request.getMotivo());

        return pagoMapper.toResponse(pagoActualizado);
    }

    @Transactional(readOnly = true)
    public ResumenCajaResponse obtenerResumenCaja(LocalDate fecha) {
        LocalDate fechaConsulta = fecha != null ? fecha : LocalDate.now();
        LocalDateTime inicio = fechaConsulta.atStartOfDay();
        LocalDateTime fin = fechaConsulta.plusDays(1).atStartOfDay();

        List<Object[]> resultados = pagoRepository.obtenerTotalesPorMetodoYPeriodo(
                EstadoPago.PAGADO,
                inicio,
                fin
        );

        Map<String, BigDecimal> totalesPorMetodo = new LinkedHashMap<>();
        for (MetodoPago metodo : MetodoPago.values()) {
            totalesPorMetodo.put(metodo.name(), BigDecimal.ZERO.setScale(2));
        }

        long cantidadTotal = 0L;
        BigDecimal totalRecaudado = BigDecimal.ZERO;

        for (Object[] row : resultados) {
            MetodoPago metodo = (MetodoPago) row[0];
            Long count = row[1] != null ? ((Number) row[1]).longValue() : 0L;
            BigDecimal monto = row[2] != null ? (BigDecimal) row[2] : BigDecimal.ZERO;

            totalesPorMetodo.put(metodo.name(), monto);
            cantidadTotal += count;
            totalRecaudado = totalRecaudado.add(monto);
        }

        return ResumenCajaResponse.builder()
                .fecha(fechaConsulta.toString())
                .cantidadPagos(cantidadTotal)
                .totalRecaudado(totalRecaudado)
                .totalesPorMetodo(totalesPorMetodo)
                .build();
    }

    private RuntimeException translateFeignException(FeignException e, String operacion) {
        int status = e.status();
        if (status == 404) {
            return new ResponseStatusException(HttpStatus.NOT_FOUND, "No se encontró la venta en el microservicio de ventas");
        }
        if (status == 400 || status == 409) {
            String body = e.contentUTF8();
            if (body != null) {
                Matcher matcher = MESSAGE_PATTERN.matcher(body);
                if (matcher.find()) {
                    return new ResponseStatusException(HttpStatus.BAD_REQUEST, matcher.group(1));
                }
            }
            return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Error en servicio de ventas: " + e.getMessage());
        }
        if (status == 401 || status == 403) {
            return new ResponseStatusException(HttpStatus.BAD_REQUEST, "El servicio de ventas rechazó la autorización del usuario actual");
        }
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "El servicio de ventas no está disponible para " + operacion + ": " + e.getMessage());
    }
}
