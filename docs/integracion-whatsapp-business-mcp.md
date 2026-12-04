# Registro de integración: WhatsApp Business Tools MCP

**Fecha:** 2026-11-18  
**Estado vigente:** se creó desde cero `Tesis Agente de Pedidos` (Business ID `1642857957301886`) y la aplicación `Agente Pedidos Tesis` (App ID `1177988764645157`). El perfil está completo, el caso de uso WhatsApp está activo y el mensaje de prueba llegó al destinatario autorizado. El backend ya implementa el callback, la firma, la deduplicación, el RAG de menú y un adaptador de Responses API compatible; Groq Free es el proveedor de pruebas y OpenAI queda reservado para el salto futuro. Faltan las claves locales y configurar el callback externo.

## Alcance de este registro

Este documento conserva el historial de la integración oficial mediante ambos MCP. Los pasos 1–19 describen intentos y decisiones anteriores; el encabezado y la sección final representan el estado vigente. Ninguna clave o token se guarda en el repositorio.

## Acciones reales ejecutadas

1. Se consultaron los servidores MCP ya configurados con `codex mcp list`.
   - Resultado: no existía una entrada para WhatsApp Business Tools.
2. Se registró globalmente el servidor remoto mediante:

   ```powershell
   codex mcp add whatsapp_business_tools --url https://mcp.facebook.com/whatsapp_business_tools
   ```

3. Codex detectó que el servidor requiere OAuth de Meta y solicitó estos permisos:
   - `business_management`
   - `whatsapp_business_management`
   - `whatsapp_business_messaging`
4. Se verificó la configuración con `codex mcp get whatsapp_business_tools` y `codex mcp list`.
   - Nombre: `whatsapp_business_tools`.
   - Transporte: Streamable HTTP.
   - URL: `https://mcp.facebook.com/whatsapp_business_tools`.
   - Estado: habilitado.
   - Autenticación: OAuth.
   - No se guardó token, clave, número ni credencial dentro del repositorio.
5. Se inició una autorización nueva con `codex mcp login whatsapp_business_tools --no-browser`.
   - Meta mostró el flujo OAuth y la persona usuaria lo completó.
   - El cliente local confirmó: `Successfully logged in to MCP server 'whatsapp_business_tools'.`
6. En la conversación original se intentó descubrir recursos del servidor.
   - Resultado: `unknown MCP server 'whatsapp_business_tools'`.
   - Motivo observado: la conversación había comenzado antes de registrar el servidor; su catálogo de herramientas no se actualizaba dinámicamente.
7. En una conversación nueva se ejecutó la consulta de empresas de `whatsapp_business_tools`.
   - Empresas administradas y accesibles mediante la autorización actual: 1.
   - Empresa encontrada: `Agenteragrestauranteproyectotitulacion` (Business ID `1649498130149071`).
   - Verificación empresarial: no verificada.
   - Perfil empresarial: incompleto.
   - Prerrequisitos: no cumplidos; el servidor informa que no hay una aplicación de desarrollador conectada.
   - No se seleccionó automáticamente la empresa. La enumeración de sus cuentas, números, plantillas y demás recursos queda pendiente de que la persona usuaria la elija expresamente.
8. La persona usuaria decidió no utilizar `Agenteragrestauranteproyectotitulacion` y solicitó preparar desde cero los recursos necesarios para un bot de WhatsApp autorizado para la tesis.
   - La empresa existente queda fuera del alcance de las operaciones posteriores.
   - No se creó ningún recurso como consecuencia de esta decisión.
   - Cada creación se presentará y confirmará por separado: cartera empresarial, aplicación de Meta, cuenta de WhatsApp Business, número telefónico, registro, suscripción de webhook y recursos posteriores.
9. Tras revisar la cartera existente en Meta Business Suite, la persona usuaria cambió la decisión y seleccionó expresamente `Agenteragrestauranteproyectotitulacion` para simplificar la integración.
   - Se volvió a consultar su estado mediante el MCP el 2026-11-17.
   - El perfil empresarial sigue incompleto, la empresa no está verificada y no tiene una aplicación de desarrollador conectada.
   - Por indicación del MCP, el flujo se detiene antes de crear o vincular cuentas, números, plantillas o webhooks. Primero debe completarse el perfil empresarial.
10. La persona usuaria abrió la página «Información del portfolio comercial» de la cartera seleccionada.
   - La interfaz muestra vacíos el nombre legal, la dirección, el teléfono del negocio y el sitio web.
   - El correo de contacto figura pendiente de confirmación; no se registró su valor en el repositorio.
   - Se indicó completar únicamente información real y verificable, confirmar el correo y no usar todavía «Agregar número de WhatsApp».
   - No se modificaron las opciones de seguridad, notificaciones, Meta One ni otros ajustes del portfolio.
11. La persona usuaria llegó a «Paso 2: Configuración de producción» del caso de uso «Conectar en WhatsApp» en Meta Developers.
   - Una nueva consulta del MCP confirmó que los prerrequisitos de aplicación ya están satisfechos; el perfil empresarial aún figura incompleto y la empresa no verificada.
   - La pantalla solicita una URL HTTPS de devolución de llamada y un token de verificación.
   - Se verificó el repositorio: no existe todavía un endpoint que responda al desafío de Meta ni una variable segura para el token de verificación; `docs/arquitectura.md` mantiene el adaptador `whatsapp` reservado para una etapa posterior.
   - Por tanto, no se deben inventar ni guardar valores en esa pantalla. Configurar el webhook requiere primero aprobar e implementar el contrato, exponer el backend por HTTPS y sincronizar SDD, contrato API y `AGENTS.md`.
12. La persona usuaria indicó que la tesis todavía no cuenta con una empresa o nombre legal verificable.
   - No se ingresarán datos empresariales ficticios ni se intentará una verificación formal con información que no pueda respaldarse.
   - Para el desarrollo de la tesis se recomienda continuar primero con los recursos de prueba de la aplicación de Meta y destinatarios controlados, manteniendo datos sintéticos.
   - El número de prueba público de Meta no aparece en los listados del MCP de WhatsApp Business y el MCP no puede enviar desde él; sus destinatarios permitidos se administran en la página de pruebas de WhatsApp de la aplicación.
   - La incorporación de un número de producción y la verificación empresarial quedan pendientes de disponer de una identidad real: un restaurante colaborador, una entidad universitaria autorizada o una persona/actividad económica que Meta admita y pueda verificarse.
13. La persona usuaria informó que Meta Developers no generó un número de prueba.
   - Se consultaron los recursos visibles de la cartera mediante el MCP: existen 0 cuentas de mensajería y 0 cuentas o números de WhatsApp de producción.
   - El MCP no devolvió un número público de prueba disponible; por diseño, esos números no se administran ni se usan para enviar desde este MCP.
   - No se creó una cuenta ni un número de producción para sustituirlo.
   - El siguiente diagnóstico debe realizarse en «Paso 1: Pruébalo» de la aplicación de Meta, donde se comprobará si la interfaz ofrece crear recursos de prueba o muestra un error/requisito concreto.
14. En «Paso 1: Pruébalo», Meta mostró el error literal `Couldn't create the test account. Please try again.` después de intentar solicitar el número gratuito.
   - La misma pantalla indica que no hay números disponibles para la aplicación.
   - Esto confirma un fallo de creación del recurso de prueba en Meta, no un error de navegación de la persona usuaria.
   - El MCP sigue mostrando 0 cuentas de mensajería y 0 números de producción; no ofrece una operación alternativa para crear el número público de prueba.
   - No se repetirá indefinidamente la solicitud ni se sustituirá por un número de producción sin una decisión explícita.
15. La persona usuaria confirmó el correo de contacto del portfolio, pero el error de creación del número de prueba continuó.
   - Se repitió la consulta de solo lectura mediante el MCP: la aplicación cumple los prerrequisitos visibles, pero el perfil empresarial continúa marcado como incompleto y no verificado.
   - Siguen existiendo 0 cuentas de mensajería y 0 cuentas o números de WhatsApp visibles.
   - La confirmación del correo no resolvió el bloqueo; no se realizaron nuevas creaciones ni intentos de registro.
16. La persona usuaria consultó si podía registrar directamente un número de producción sin configurar todavía el webhook.
   - El registro del número y la configuración del webhook son tareas separadas en la interfaz de Meta, por lo que el formulario puede permitir iniciar primero el registro.
   - Sin webhook, el backend no puede recibir mensajes entrantes ni actualizaciones de estado; por tanto, no existe un bot conversacional operativo aunque pudiera realizarse algún envío saliente.
   - No se recomendó registrar el número mientras el perfil empresarial siga incompleto y el backend carezca de endpoint HTTPS, validación de firma y deduplicación.
   - Antes de añadir un número real se confirmarán por separado el número autorizado, el nombre visible y las condiciones de uso; no se creó ningún recurso.
17. Meta Business Settings mostró el aviso `Passkey required` para la única persona administradora del portfolio.
   - El aviso exige activar una llave de acceso en la cuenta personal de Facebook antes de administrar el portfolio.
   - No se desactivaron requisitos de seguridad ni se automatizó la creación de la llave.
   - Se indicó realizar la configuración personalmente desde el Centro de cuentas y volver después a actualizar Business Settings.
18. Se auditó la autenticidad y el alcance de la integración MCP instalada.
   - `codex mcp get whatsapp_business_tools` confirma el endpoint `https://mcp.facebook.com/whatsapp_business_tools`, transporte Streamable HTTP, OAuth y estado habilitado.
   - La llamada de conectividad respondió `pong` y la consulta empresarial siguió funcionando; por tanto, este es el WhatsApp Business Tools MCP oficial de Meta y está autenticado.
   - La documentación oficial de `meta/agentic-tools` indica que el flujo integral `whatsapp-business-integration` utiliza dos MCP: WhatsApp Business Tools y Meta Social Technologies (`https://mcp.facebook.com/devtools`).
   - En la instalación actual no existe una entrada `devtools` en `codex mcp list` ni se encontró instalada la skill oficial `whatsapp-business-integration`.
   - El MCP actual puede administrar cuentas, números de producción, verificación/registro, suscripciones, plantillas y envíos sujetos a requisitos y confirmaciones; no sustituye la creación/configuración de la aplicación de Meta ni la implementación del webhook en el backend.
19. La persona usuaria decidió reiniciar la configuración con una aplicación nueva y solicitó instalar las piezas oficiales faltantes.
   - Se instaló la skill `whatsapp-business-integration` desde `meta/agentic-tools`, ruta oficial `plugins/devtools/skills/whatsapp-business-integration`, en el directorio local de skills de Codex.
   - Se registró globalmente Meta Social Technologies MCP con el endpoint oficial `https://mcp.facebook.com/devtools`.
   - El flujo OAuth de `devtools` fue autorizado correctamente; `codex mcp login devtools` confirmó `Successfully logged in to MCP server 'devtools'`. No se registraron credenciales en el repositorio.
   - Todavía no se ha creado la nueva aplicación, cartera, cuenta de WhatsApp, número, webhook, plantilla ni mensaje.
   - La nueva integración no reutilizará los activos de WhatsApp creados o intentados en el flujo anterior salvo una decisión explícita posterior.
   - Ambos MCP aparecen habilitados con OAuth en `codex mcp list`, pero esta conversación se inició antes de agregar `devtools` y su catálogo no incorporó dinámicamente las herramientas `mcp__devtools__*`; se requiere recargar Codex y continuar en una conversación nueva antes de crear la aplicación.

## Estado vigente y próximo paso

La integración vigente usa exclusivamente `Tesis Agente de Pedidos` (Business ID `1642857957301886`) con `Agente Pedidos Tesis` (App ID `1177988764645157`). La cartera anterior `Agenteragrestauranteproyectotitulacion` queda fuera del flujo nuevo. El número público de prueba y su destinatario autorizado permiten continuar sin la SIM real.

El siguiente paso externo, que exige confirmación separada, es levantar el backend con secretos escritos personalmente en `.env`, exponerlo por HTTPS y configurar el callback `/webhooks/whatsapp` con los campos `messages`, `message_template_status_update`, `account_update` y `phone_number_name_update`. Después se responderá al mensaje de prueba para validar el circuito completo. La SIM real se incorporará posteriormente sin cambiar el contrato del backend.

Si la autorización expirara o Meta la rechazara, la persona dueña o administradora de la cartera empresarial puede reiniciarla con:

```powershell
codex mcp login whatsapp_business_tools
```

No se debe compartir contraseña, código de autenticación de dos factores ni token por chat. Antes de cualquier operación de escritura se volverá a comprobar el estado vigente y se respetarán las confirmaciones exigidas por el MCP.

## Decisiones y datos que se solicitarán antes de crear recursos

Cuando el MCP exponga las carteras empresariales y activos autorizados, se confirmarán contigo, sin inferirlos:

1. La cartera empresarial de Meta y, si hay varias, cuál se usará para la tesis.
2. Si se reutilizará una cuenta de WhatsApp Business y un número existentes o se creará uno de prueba.
3. Nombre visible del negocio y su categoría, si Meta lo solicita.
4. Número telefónico que se conectará y cómo se recibirá el código de verificación. No se publicará ni se añadirá sin tu indicación.
5. Nombre y correo de los administradores autorizados, solo cuando Meta los solicite explícitamente.
6. Si la configuración será de prueba o de producción; para el MVP de tesis se priorizará un entorno de prueba y datos ficticios.
7. Qué eventos o mensajes se conectarán posteriormente al backend. Esta integración requerirá antes un contrato documentado, aislamiento por `restaurante_id`, deduplicación por identificador externo, validación de firma y `correlation_id`.

## Límites actuales

- El código del bot está implementado, pero no puede llamar a Groq ni Meta hasta que la persona usuaria complete las claves locales. OpenAI permanece desactivado durante las pruebas.
- La respuesta STAFF del CRM todavía no se envía por WhatsApp; solo responde el agente automático.
- El proyecto no debe guardar contraseñas, tokens ni datos de pago en texto plano.
- No se crean pedidos ni reservas desde el agente; el número real, publicación y pagos de Meta siguen pendientes.
