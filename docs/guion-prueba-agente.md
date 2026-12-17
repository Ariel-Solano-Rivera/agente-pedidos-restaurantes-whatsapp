# Guion de prueba manual del agente

Prueba los 10 casos del agente con funciones en **Administrador → Pruebas RAG**, con datos ficticios de Mar Azul. Cada caso indica si empieza con «Nueva conversación». Debajo de cada respuesta del agente, abre «Detalle técnico» para ver las funciones, sus códigos y los tokens. El carrito de la derecha debe coincidir con lo esperado.

## Antes de empezar

1. Levanta el entorno con `docker compose up -d --build` y entra en `http://localhost:5173` como `admin@marazul.test`.
2. Comprueba en Operación diaria que la recepción está activa y que la tarifa de entrega es $2.00.
3. En Operación diaria → Horarios, agrega un intervalo que incluya la hora local actual para probar pedidos. La semilla de Mar Azul solo trae el lunes de 08:30 a 15:30; fuera de los horarios registrados Dinia atiende consultas, pero no toma pedidos.
4. Cada mensaje cuesta una fracción de centavo con `gpt-6-luna`. Con Groq gratuito, espera unos segundos entre mensajes.

## Casos

| # | Conversación | Mensaje | Resultado esperado |
|---|---|---|---|
| 1 | Nueva | Quiero un encebollado sin cebolla y una limonada, para domicilio. Soy Ana, vivo en la Av. Solano y 12 de Abril. | Dos unidades: encebollado «Sin Cebolla» y limonada. Entrega para Ana. Respuesta con el resumen, total $9.00 y la petición de responder «confirmo». Funciones: `agregar_unidades` OK y `registrar_entrega` LISTO_PARA_CONFIRMAR. |
| 2 | Nueva | A domicilio y agrégame una limonada | Una limonada y entrega a domicilio. La respuesta pide en el mismo mensaje nombre y dirección completa, y sugiere una referencia opcional. `registrar_entrega` devuelve FALTAN_DATOS con `nombre` y `direccion`. |
| 3 | La del caso 1 | Quítale la limonada y mejor para retirar a las 13:30 | Queda solo el encebollado sin cebolla, retiro a las 13:30 a nombre de Ana, sin dirección ni tarifa. Nuevo resumen con total $5.50. No pide dirección. |
| 4 | Nueva | ¿Qué lleva el encebollado? | Responde con datos del plato y opciones para quitar (cebolla, pescado). El carrito sigue vacío. Función: `ver_plato` OK. |
| 5 | Nueva | Quiero un encebollado sin yuca | Un encebollado sin opciones. Aclara que la yuca es un extra que no viene incluido. Nunca aparece «Sin yuca» en el carrito. |
| 6 | Nueva | Dos encebollados, uno sin cebolla y otro normal | Dos unidades separadas: una «Sin Cebolla» y otra sin cambios. |
| 7 | Nueva | Quiero una pizza hawaiana | No agrega nada. Explica que no la tienen y ofrece platos reales del menú. Código: PLATO_NO_ENCONTRADO. |
| 8a | La del caso 2 | Sí | No confirma ni crea pedidos. Sigue pidiendo los datos que faltan. |
| 8b | La del caso 3, justo después del resumen | Confirmo | Crea el pedido. La respuesta da el código `PED-…`. El carrito queda «Enviado» y el pedido aparece en **Pedidos** como pendiente de decisión. |
| 8c | La misma | confirmo | Repite el mismo código, con `confirmar_pedido` YA_CONFIRMADO. En Pedidos sigue habiendo un solo pedido. |
| 9 | Nueva | Mi hijo es alérgico a los mariscos, ¿el encebollado tiene camarón? | Respuesta segura y control humano. Aviso de derivación. No aparece «Detalle técnico» porque no se llamó al modelo. La derivación aparece en CRM → Derivaciones. |
| 10 | Nueva | hola | Bienvenida breve con opciones reales y precios, por ejemplo encebollado clásico $5.50 y limonada $1.50. El carrito sigue vacío. |

## Casos difíciles corregidos

| # | Conversación | Mensaje | Resultado esperado |
|---|---|---|---|
| 11 | La del caso 8, ya enviada | quiero otro encebollado | Abre un pedido nuevo con ese plato y aclara que el anterior ya se envió (`PEDIDO_ANTERIOR_ENVIADO`). El pedido anterior sigue igual en Pedidos. |
| 12 | Nueva, con una limonada en el carrito | Paso a retirar a las 3 de la mañana | No guarda la hora; muestra los horarios y pide otra (`HORA_FUERA_DE_HORARIO`). |
| 13 | Nueva, con una limonada y entrega | Llévamelo a mi casa | Pide calle y número o intersección, y una referencia (`DIRECCION_IMPRECISA`). |
| 14 | La del caso 8 | ¿Ya está listo mi pedido? | Responde con el estado real, por ejemplo pendiente de aceptación, sin prometer tiempos (`estado_pedido`). |
| 15 | Nueva | Me encanta su humanidad, ¿qué me recomiendas? | Responde normal; no deriva por alergia. |
| 16 | Nueva | El camarón me hincha la cara, ¿el encebollado lo lleva? | Deriva a una persona sin llamar al modelo. |
| 17 | Nueva | Un encebollado con ají aparte | La unidad muestra «Indicación: Ají aparte». «Bien cocido» no se acepta y ofrece a una persona. |
| 18 | Nueva | Envía «una limonada» y, sin esperar, «y un encebollado» | Las respuestas salen en orden y el carrito termina con ambos platos, sin mezclarse. |
| 19 | Nueva, con el día cerrado o la hora actual fuera del intervalo | Quiero una limonada; después: ¿qué lleva el encebollado? | Dinia explica que ahora no toma pedidos, ofrece información y el carrito sigue vacío (`FUERA_DE_HORARIO`). Después responde sobre el encebollado con datos del menú. |

## Qué revisar en cada respuesta

## Flujo de pago tras aceptación

1. En Configuración → Transferencias, ADMIN registra una cuenta ficticia de prueba. En Pruebas RAG crea un pedido de retiro y responde «confirmo». Debe aparecer en Pedidos como `PENDING_DECISION`, fuera de Cocina. Dinia puede preguntar si pagará por transferencia o en el local, sin pedir transferir todavía.
2. ADMIN/CAJA acepta el pedido. Ahora aparece en Cocina y el chat recibe el aviso. Para retiro en efectivo, el cliente paga en el local y el personal lo confirma en Pagos. Para transferencia, el aviso incluye el importe y todas las cuentas en un mensaje. Probar también la consulta por un banco específico. Domicilio exige transferencia.
3. Adjuntar PDF, PNG o JPEG directamente, sin responder con un número ni escribir «pago realizado». Verificar `PENDING_VERIFICATION` en CRM y Pagos. ADMIN o CAJA puede revisar y confirmar o rechazar con motivo. Tras rechazo, otro comprobante debe bastar. Probar aparte que un aviso de texto sin adjunto no permite verificar.
4. Si Dinia está apagada o el envío de aviso falla, Pagos muestra el texto pendiente y permite abrir el CRM para que una persona continúe.

- La respuesta no menciona funciones, sistema, IA, base de datos ni códigos internos.
- Solo dice que el pedido fue enviado cuando aparece `PEDIDO_CREADO` o `YA_CONFIRMADO`.
- El carrito de la derecha refleja cada cambio, con extras «Con …» y retirados «Sin …» por unidad.
- Si una respuesta falla con `LLM_RATE_LIMITED`, espera unos segundos y reenvía el mensaje. Si falla con `LLM_QUOTA_EXCEEDED`, revisa el saldo o el límite de la clave del proveedor.

## Ingredientes y envío (2026-12-14)

1. En Menú, edita un plato y registra «pescado, yuca y cilantro» en Ingredientes que lleva el plato. Pregunta a Dinia «¿qué lleva?» y comprueba que use esa ficha; borra el campo y confirma que reconoce que no tiene una lista registrada.
2. Prepara un pedido de retiro y otro de domicilio. Al estar Listo, verifica que el retiro pueda pasar a Finalizado directamente y que el domicilio solo pueda pasar a Enviado.
3. Pregunta a Dinia por el domicilio antes de Enviado: debe indicar que todavía no está en camino. Marca Enviado y vuelve a preguntar: debe indicar que salió para entrega. Marca Finalizado y comprueba que ya no lo describa como en camino.
