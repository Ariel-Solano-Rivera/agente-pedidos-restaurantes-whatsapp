# Plataforma administrativa — tesis

Prototipo de tesis con panel administrativo, API reactiva, PostgreSQL y un primer bot de consulta para WhatsApp Business. El bot usa datos ficticios de Mar Azul, recupera el menú con RAG textual y redacta mediante OpenAI; Groq queda como alternativa gratuita al cambiar solo `LLM_PROVIDER`.

## Arranque

```powershell
Copy-Item .env.example .env
docker compose up --build
```

Abrir `http://localhost:5173`. La API queda en `http://localhost:8080` y PostgreSQL localmente en el puerto `55478`. Si ese puerto está ocupado, cambiar `POSTGRES_PORT` en `.env` antes de iniciar Compose.

Usuarios de demostración (todos con contraseña `password`):

- `platform@tesis.test` — PLATFORM_ADMIN; crea y habilita o deshabilita negocios desde «Negocios».
- `admin@marazul.test` — ADMIN
- `caja@marazul.test` — CAJA
- `cocina@marazul.test` — COCINA
- `admin@sierraverde.test` — ADMIN del segundo restaurante ficticio, para comprobar aislamiento.

Para detener: `docker compose down`. Para reiniciar los datos ficticios del proyecto: `docker compose down -v` y luego `docker compose up --build`.

Con los servicios ya levantados, se puede repetir la comprobación básica con `powershell -ExecutionPolicy Bypass -File scripts/smoke.ps1`.

## Activar el bot de prueba

El repositorio no contiene secretos. Después de copiar `.env.example` a `.env`, completa personalmente:

- `WHATSAPP_VERIFY_TOKEN`, `META_APP_SECRET` y `WHATSAPP_ACCESS_TOKEN`;
- los IDs del número y de la cuenta de WhatsApp Business de prueba;
- `WHATSAPP_RESTAURANT_ID=11111111-1111-1111-1111-111111111111` para Mar Azul;
- `OPENAI_API_KEY`; el proveedor por defecto es `openai` con `gpt-6-luna`. Para la alternativa gratuita, `LLM_PROVIDER=groq` y `GROQ_API_KEY`, con `openai/gpt-oss-120b`.

Sin esos valores el panel y la API administrativa arrancan normalmente; el callback no puede verificarse y el agente devuelve `LLM_NOT_CONFIGURED` solo si se intenta procesar un mensaje. Para una prueba local, exponer `http://localhost:8080` mediante un túnel HTTPS y registrar `<URL>/webhooks/whatsapp` como callback de Meta. Nunca pegar las claves en documentación, commits o conversaciones. Cambiar entre `LLM_PROVIDER=openai` y `LLM_PROVIDER=groq` no altera los contratos del agente.

## Operativo hoy

- Inicio de sesión HTTP Basic de demostración, roles y aislamiento por `restaurante_id` resuelto desde el usuario autenticado. `PLATFORM_ADMIN` es una cuenta global separada que crea negocios y su primer ADMIN, sin entrar en datos de esos restaurantes.
- Menú con categorías, platos, variantes, extras, ingredientes retirables, instrucciones y disponibilidad; ADMIN puede crear categorías y platos por API; ADMIN/CAJA registra ajustes de disponibilidad idempotentes.
- Pausa de recepción, zonas/tarifas y horarios en el panel; ADMIN modifica configuración.
- Pedidos sintéticos con filtros, búsqueda y paginación; ADMIN/CAJA avanzan y retroceden con motivo; COCINA avanza a preparando/listo, deshace su último cambio y no ve montos.
- Consulta de pagos y toma/liberación de derivaciones humanas; un pago no se confirma automáticamente.
- Webhook de WhatsApp con desafío, firma HMAC, deduplicación, entrada al CRM, respuesta automática de texto y derivación de alergias o contenido no textual.
- RAG textual aislado por restaurante sobre menú, variantes, precios, ingredientes, extras y disponibilidad; Groq u OpenAI, según `LLM_PROVIDER`, solo redactan la respuesta.

Los contratos, permisos, entradas, salidas y errores están en [docs/contratos-api.md](docs/contratos-api.md). Arquitectura y organización paralela: [docs/arquitectura.md](docs/arquitectura.md).

## Desarrollo guiado por especificaciones

El proyecto mantiene especificaciones junto al código: [frontend/sdd/](frontend/sdd/) y [backend/sdd/](backend/sdd/). Antes de cambiar una funcionalidad, consultar su `index.md` y actualizar el documento de módulo, el índice y `AGENTS.md` en la misma tarea o commit. La regla completa está en `AGENTS.md`.

## Deliberadamente pendiente

El bot todavía no crea carritos, pedidos ni reservas. También quedan pendientes el número real, el alojamiento HTTPS estable, plantillas, adjuntos, estados de entrega y el envío de respuestas STAFF del CRM por WhatsApp.
