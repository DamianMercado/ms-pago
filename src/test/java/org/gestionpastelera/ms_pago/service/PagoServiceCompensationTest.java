package org.gestionpastelera.ms_pago.service;

import feign.FeignException;
import feign.Request;
import org.gestionpastelera.ms_pago.client.VentaClient;
import org.gestionpastelera.ms_pago.client.dto.VentaClientResponse;
import org.gestionpastelera.ms_pago.dto.request.PagoRequest;
import org.gestionpastelera.ms_pago.dto.response.PagoResponse;
import org.gestionpastelera.ms_pago.enums.EstadoPago;
import org.gestionpastelera.ms_pago.enums.MetodoPago;
import org.gestionpastelera.ms_pago.event.SqsEventPublisher;
import org.gestionpastelera.ms_pago.mapper.PagoMapper;
import org.gestionpastelera.ms_pago.model.Pago;
import org.gestionpastelera.ms_pago.repository.PagoRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Optional;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PagoServiceCompensationTest {

    @Mock
    private PagoRepository pagoRepository;
    @Mock
    private PagoMapper pagoMapper;
    @Mock
    private VentaClient ventaClient;
    @Mock
    private TransactionTemplate transactionTemplate;
    @Mock
    private SqsEventPublisher sqsEventPublisher;

    private PagoService pagoService;

    @BeforeEach
    void setUp() {
        pagoService = new PagoService(pagoRepository, pagoMapper, ventaClient, transactionTemplate, sqsEventPublisher);
    }

    @Test
    void compensaPagoAnulandoYLiberandoVentaIdActivaSiFallaActualizarVenta() {
        VentaClientResponse venta = VentaClientResponse.builder()
                .id(55L)
                .clienteRut("44444444-4")
                .clienteNombre("Andrea Cliente")
                .totalVenta(new BigDecimal("16500"))
                .estadoVenta("PENDIENTE_PAGO")
                .build();

        when(ventaClient.obtenerVentaPorId(55L)).thenReturn(venta);
        when(pagoRepository.existsByVentaIdAndEstadoPago(55L, EstadoPago.PAGADO)).thenReturn(false);
        when(pagoRepository.findByNumeroComprobante(any())).thenReturn(Optional.empty());

        Pago pagoGuardado = Pago.builder()
                .id(88L)
                .ventaId(55L)
                .ventaIdActiva(55L)
                .estadoPago(EstadoPago.PAGADO)
                .numeroComprobante("CMP-20261130-TEST")
                .build();

        when(pagoRepository.save(any(Pago.class))).thenReturn(pagoGuardado);
        when(pagoRepository.findByIdConLock(88L)).thenReturn(Optional.of(pagoGuardado));
        when(pagoMapper.toResponse(pagoGuardado)).thenReturn(PagoResponse.builder()
                .id(88L)
                .ventaId(55L)
                .numeroComprobante("CMP-20261130-TEST")
                .build());

        when(transactionTemplate.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(mock(TransactionStatus.class));
        });
        doAnswer(inv -> {
            @SuppressWarnings("unchecked")
            Consumer<TransactionStatus> action = inv.getArgument(0);
            action.accept(mock(TransactionStatus.class));
            return null;
        }).when(transactionTemplate).executeWithoutResult(any());

        Request dummyReq = Request.create(Request.HttpMethod.PUT, "/api/v1/ventas/55/estado",
                Collections.emptyMap(), null, StandardCharsets.UTF_8, null);
        doThrow(new FeignException.ServiceUnavailable("Timeout", dummyReq, null, Collections.emptyMap()))
                .when(ventaClient).actualizarEstadoVenta(anyLong(), any());

        PagoRequest request = PagoRequest.builder()
                .ventaId(55L)
                .metodoPago(MetodoPago.TARJETA_DEBITO)
                .monto(new BigDecimal("16500"))
                .build();

        assertThrows(ResponseStatusException.class, () -> pagoService.crearPago(request, "33333333-3"));

        assertEquals(EstadoPago.ANULADO, pagoGuardado.getEstadoPago());
        assertNull(pagoGuardado.getVentaIdActiva());
        verify(pagoRepository, times(2)).save(any(Pago.class));
        verifyNoInteractions(sqsEventPublisher);
    }
}
