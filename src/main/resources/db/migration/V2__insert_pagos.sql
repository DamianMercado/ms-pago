-- Pagos iniciales
INSERT INTO pago (id, venta_id, cliente_rut, cliente_nombre, monto, metodo_pago, estado_pago, numero_comprobante, cajero_rut, fecha_pago, notas)
SELECT 1, 1, '44444444-4', 'Andrea Cliente', 32400.00, 'TARJETA_DEBITO', 'PAGADO', 'COMP-2026-0001', '33333333-3', NOW(), 'Pago con tarjeta débito en caja 1'
WHERE NOT EXISTS (SELECT 1 FROM pago WHERE numero_comprobante = 'COMP-2026-0001');
