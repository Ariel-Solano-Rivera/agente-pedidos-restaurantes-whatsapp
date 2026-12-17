# Catálogo de opciones de menú

## Propósito y alcance

Centraliza categorías, presentaciones, ingredientes y bancos reutilizables del restaurante. Evita definir estos valores libres dentro de los formularios de platos y cuentas para transferencias.

## Fuente y dependencias

- Código: `src/features/catalogo/CatalogPage.tsx` y `catalog.css` (rediseño, etapa 8); kit `src/design/forms.css` (`ds-form-dialog`) y botones `ds-icon-btn` del sistema de diseño.
- API: `GET /menu/categories`, `GET /menu/catalog/presentations`, `GET /menu/catalog/ingredients`, `GET /menu/catalog/banks`; operaciones `POST`, `PUT` y `DELETE` administrativas correspondientes.
- Roles: todos consultan; solo ADMIN crea, edita o elimina.

## Comportamiento visible

- Pestañas Categorías, Presentaciones, Ingredientes y Bancos con su contador. Cada pestaña muestra título, explicación, búsqueda por nombre, tabla con nombre, descripción (categorías), estado «Activo» o «Inactivo» con icono, y el conteo «N de M registros».
- ADMIN ve «Agregar ‹tipo›» y, por fila, editar y eliminar como botones de icono de 44 px con nombre accesible. Alta y edición usan un diálogo `ds-modal ds-form-dialog` con el nombre precargado; eliminar pide confirmación en un `<dialog>` que explica la regla (las categorías solo se borran sin platos; presentaciones e ingredientes no alteran copias). Los resultados se informan con un aviso con icono.
- Menú ya no crea categorías. Al crear un plato, la presentación se selecciona desde el Catálogo; los ingredientes se seleccionan para retirables o extras, y cada extra recibe su recargo propio.
- Configuración → Transferencias selecciona el banco activo desde esta pestaña. El diálogo de Bancos permite activar o desactivar un banco; uno inactivo no se ofrece para cuentas nuevas. Los bancos ya usados antes de V27 se migran aquí. Un banco en uso por alguna cuenta no se puede borrar; los pagos anteriores conservan su copia.
- CAJA y COCINA ven el catálogo en modo lectura.

## Validaciones y errores

- Nombres vacíos o duplicados son rechazados por el backend dentro del restaurante autenticado.
- No se puede borrar una categoría si conserva platos asociados. Presentaciones e ingredientes se eliminan del catálogo sin alterar opciones ya copiadas en platos o pedidos.
- No se puede borrar un banco mientras una cuenta del restaurante lo use (`BANK_IN_USE`).
- El frontend muestra errores de alta y edición dentro del diálogo, y los de eliminación en la sección seleccionada. El selector conserva el modo de solo lectura de CAJA y COCINA.

## Pruebas

- `npm run build` y `npm run lint`; `ConversationPaymentIntegrationTest` cubre CRUD y asociación de bancos. La comprobación visual de la nueva pestaña queda para el usuario a petición suya.
- Confirmar aislamiento entre restaurantes y que un plato solo acepta IDs activos del catálogo del restaurante.

## TBD / exclusiones

- Activar/desactivar presentaciones, ingredientes y categorías desde la interfaz.
