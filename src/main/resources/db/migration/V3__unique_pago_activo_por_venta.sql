ALTER TABLE pago ADD COLUMN venta_id_activa BIGINT NULL;
UPDATE pago SET venta_id_activa = venta_id WHERE estado_pago = 'PAGADO';
CREATE UNIQUE INDEX uq_pago_venta_activa ON pago (venta_id_activa);
