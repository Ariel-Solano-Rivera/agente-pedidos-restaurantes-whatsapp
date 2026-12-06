# Ejecución local

1. Copiar `.env.example` a `.env` y reemplazar solo valores locales de demostración.
2. Ejecutar `docker compose up --build`. PostgreSQL usa el puerto local `55478` por defecto; si está ocupado, ajustar `POSTGRES_PORT` en `.env`.
3. Abrir `http://localhost:5173`.
4. Usuarios ficticios iniciales: `platform@tesis.test`, `admin@marazul.test`, `caja@marazul.test`, `cocina@marazul.test`; contraseña: `password`. La cuenta Plataforma crea negocios y su primer ADMIN; `admin@sierraverde.test` permite verificar el aislamiento entre dos restaurantes ficticios. Cambiar estas credenciales antes de cualquier uso que no sea la demostración local.

## Probar el agente sin WhatsApp

1. Iniciar sesión como un ADMIN ficticio, por ejemplo `admin@marazul.test`.
2. Abrir **Administrador → Pruebas RAG** y escribir una consulta sobre el menú. Esta pantalla usa la misma recuperación RAG y el mismo proveedor configurado en el backend, pero no llama a Meta ni a WhatsApp. «¿Qué tienen?» recupera un resumen verificable del menú; si antes se habló de un ingrediente o plato, reutiliza ese tema.
3. Para probar una derivación segura, enviar una frase que mencione una alergia. El chat quedará en control humano y el hilo podrá revisarse desde **Abrir en CRM**.

Para recorrer los 10 casos del agente con funciones, seguir [guion-prueba-agente.md](guion-prueba-agente.md). Bajo cada respuesta, «Detalle técnico» muestra funciones, códigos, duración y tokens.

Si el backend responde `LLM_NOT_CONFIGURED`, configurar únicamente la clave del proveedor elegido en el `.env` local y volver a levantar el backend. No pegar esa clave en el chat ni en el repositorio.

La base de datos usa un volumen Docker. Para reiniciar solamente datos ficticios: `docker compose down -v`; esto borra el volumen del proyecto.

## Compilar y probar sin Docker Compose

- Backend (JDK 21): `cd backend && ./mvnw test` ejecuta pruebas unitarias y de integración. Las de integración levantan PostgreSQL con Testcontainers, así que Docker debe estar abierto. `./mvnw -DskipTests package` solo compila.
- Frontend (Node 22): `cd frontend && npm ci && npm run lint && npm run build`.
- Frontend en modo desarrollo (recarga en caliente): con `db` y `backend` levantados, detener el contenedor `frontend` (`docker compose stop frontend`) y ejecutar `cd frontend && npm run dev`. Vite sirve en `http://localhost:5173` y reenvía `/api` a `http://localhost:8080` (cambiar con `VITE_API_PROXY`).
- Prueba de humo con el stack levantado: `pwsh -File scripts/smoke.ps1`.
# Tarifa de entregas

En **Operación diaria → Entrega**, ADMIN configura una tarifa fija por pedido. Mar Azul Ficticio empieza con **$2,00**; los demás restaurantes deben indicar su propia tarifa antes de aceptar entregas. El chat pide nombre y dirección completa para entrega, o nombre y hora para retiro. No se necesita Mapbox ni una zona. El carrito muestra el total y solo crea una solicitud visible en **Pedidos** cuando el cliente responde «confirmar» después del resumen. Para probar una edición, escribe «quiero un encebollado sin cebolla» y luego «sin pescado también»: debe quedar una sola unidad con ambas retiradas.
