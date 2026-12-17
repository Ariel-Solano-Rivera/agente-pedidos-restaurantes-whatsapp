# Módulo de intervención humana

El comando explícito de reinicio por WhatsApp resuelve una derivación `OPEN` aún sin responsable y vuelve a Dinia. Nunca interrumpe una derivación `IN_PROGRESS`; tras liberarla, el cliente puede repetir el comando.

## Propósito y alcance

Permite a ADMIN o CAJA consultar, tomar y liberar derivaciones, y mantiene `conversation.control_mode` sincronizado con la derivación. El CRM (`crm.md`) reutiliza estas operaciones. También expone un contrato interno de lectura para el dashboard.

## Fuente y dependencias

- Código: `intervencion/HandoffController.java`, `intervencion/HandoffReportingService.java` (contrato interno) y `intervencion/CrmController.java` (ver `crm.md`).
- Tablas: `human_handoff` (CHECK `OPEN|IN_PROGRESS|RESOLVED`, V12), `conversation` (CHECK `AGENT|HUMAN`), `app_user`, `audit_log`.

## Contratos y permisos

- `GET /handoffs`, `POST /handoffs/{id}/claim`, `POST /handoffs/{id}/release`: ADMIN o CAJA; los cambios responden 204.
- **Tomar** solo procede si la derivación está `OPEN` o ya está `IN_PROGRESS` asignada al mismo usuario (repetirlo no cambia nada). La deja `IN_PROGRESS`, asigna el usuario y pone `control_mode = HUMAN`. Si otra persona la tiene o ya está resuelta, devuelve 409 `HANDOFF_TAKEN`.
- **Liberar** solo procede para quien la tiene `IN_PROGRESS`: la deja `RESOLVED` y devuelve el control a `AGENT`. En otro caso devuelve 409 `HANDOFF_NOT_HELD`.
- Tras liberar, el siguiente turno del agente recibe el estado `RESOLVED` y las respuestas recientes `STAFF` como contexto. La intervención anterior no obliga a derivar otra vez; una nueva mención de alergia sí conserva su regla de seguridad.
- Con `bot_enabled=false`, liberar una derivación tomada devuelve 409 `BOT_DISABLED`. Al reactivar Dinia, las derivaciones manuales aún `OPEN` se resuelven y vuelven a IA; las `IN_PROGRESS` siguen a cargo de su responsable. Las respuestas del personal a WhatsApp salen por el mismo número receptor; Pruebas RAG permanece local.
- Si la derivación no existe o es de otro restaurante, devuelve 404 `HANDOFF_NOT_FOUND`.

## Validaciones y efectos de estado

- Tomar y liberar actualizan la derivación y la conversación dentro de una transacción reactiva. La condición del `UPDATE … RETURNING` evita que dos personas tomen la misma derivación.
- El agente de consulta respeta `control_mode` y no responde bajo control humano; Pruebas RAG y el webhook guardan cada mensaje entrante como `SKIPPED`, visible para el personal. El cliente puede enviar más mensajes sin esperar a que se libere el control.
- Si el agente ofrece consultar con una persona una personalización no verificada, una aceptación explícita del cliente crea o reutiliza una derivación `OPEN` mediante `ConversationResponseService.handoff` y cambia el control a `HUMAN` en Pruebas RAG y WhatsApp. Un «sí» aislado sin esa oferta previa no deriva.

## Aislamiento, trazabilidad e idempotencia

- Todas las consultas y actualizaciones incluyen el restaurante autenticado.
- Cada toma o liberación efectiva registra `HANDOFF_CLAIM` o `HANDOFF_RELEASE` en `audit_log`, con usuario y `correlation_id`.

## Pruebas

- `CrmIntegrationTest`: toma repetida por el dueño, toma rechazada para otra persona, liberación ajena rechazada, auditoría y aislamiento entre restaurantes.
- `RagTestChatIntegrationTest.acceptingAnOfferedCustomizationConsultationOpensHumanHandoff` verifica que, tras una opción no permitida y la aceptación del cliente, `derivar_a_persona` pasa la conversación a `HUMAN` con una derivación `OPEN`.

## TBD / exclusiones

- El webhook ya crea una derivación automática para alergias y contenido no textual. Reasignación, prioridad, SLA y más motivos automáticos quedan pendientes.
- **TBD:** ¿liberar debe resolver la derivación o devolverla a `OPEN`? Hoy la resuelve.
