# ToolRent

Sistema de gestión de arriendo de herramientas: inventario por unidades, préstamos y devoluciones, tarifas, multas, daños, kardex de movimientos y reportes.

El proyecto se compone de un backend **Spring Boot 3.5 / Java 17** con **PostgreSQL**, un frontend **React 19 + Vite + Tailwind**, autenticación con **Keycloak** (OAuth2 / JWT) y un despliegue con **Docker Compose** que levanta 3 réplicas de cada capa detrás de balanceadores **Nginx**.

---

## Tabla de contenidos

- [Arquitectura](#arquitectura)
- [Stack tecnológico](#stack-tecnológico)
- [Estructura del repositorio](#estructura-del-repositorio)
- [Requisitos previos](#requisitos-previos)
- [Configuración de Keycloak](#configuración-de-keycloak)
- [Ejecución en desarrollo](#ejecución-en-desarrollo)
- [Despliegue con Docker Compose](#despliegue-con-docker-compose)
- [Variables de entorno](#variables-de-entorno)
- [Modelo de dominio](#modelo-de-dominio)
- [API REST](#api-rest)
- [Módulos del frontend](#módulos-del-frontend)
- [Tests](#tests)
- [Notas y limitaciones conocidas](#notas-y-limitaciones-conocidas)

---

## Arquitectura

```
                    Navegador
                        |
              http://HOST_IP:8070
                        |
              +---------v---------+
              |  nginx-frontend   |  (load balancer, 8070 -> 80)
              +---------+---------+
                        |
        +---------------+---------------+
        |               |               |
   frontend1       frontend2       frontend3     (build de React servido por Nginx)
        |               |               |
        +---------------+---------------+
                        |
              http://HOST_IP:8081
                        |
              +---------v---------+
              |   nginx-backend   |  (load balancer, 8081)
              +---------+---------+
                        |
        +---------------+---------------+
        |               |               |
    backend1        backend2        backend3     (Spring Boot, 8081)
        |               |               |
        +---------------+---------------+
                        |
        +---------------+---------------+
        |                               |
   PostgreSQL (5432)             Keycloak (8080)
   toolrent_db                   realm: toolrent-realm
```

> **Importante:** PostgreSQL y Keycloak **no** forman parte de `compose.yml`. Deben estar corriendo por separado en el host indicado por la variable `HOST_IP`.

El frontend obtiene el token desde Keycloak y lo adjunta como `Authorization: Bearer <token>` en cada petición mediante un interceptor de Axios ([http-common.js](frontend/src/http-common.js)). El backend valida el JWT como *OAuth2 Resource Server* y convierte los `realm_access.roles` del token en authorities `ROLE_*` ([SecurityConfig.java](backend/src/main/java/com/toolrent/backend/security/SecurityConfig.java)).

---

## Stack tecnológico

| Capa | Tecnologías |
|------|-------------|
| Backend | Java 17, Spring Boot 3.5.4, Spring Data JPA, Spring Security, OAuth2 Resource Server, Lombok, Maven |
| Base de datos | PostgreSQL (esquema generado por Hibernate, `ddl-auto=update`) |
| Frontend | React 19, Vite 7, React Router 7, Tailwind CSS 3, Axios, lucide-react |
| Autenticación | Keycloak 26 (`keycloak-js`, `@react-keycloak/web`) |
| Infraestructura | Docker, Docker Compose, Nginx (balanceo y servido de estáticos) |
| Testing | JUnit 5, Spring Boot Test, Mockito, H2 en memoria |

---

## Estructura del repositorio

```
toolrent/
├── compose.yml                 # 3 frontends + 3 backends + 2 balanceadores Nginx
├── nginx-frontend.conf         # upstream de los 3 contenedores frontend
├── nginx-backend.conf          # upstream de los 3 contenedores backend
├── .env.example                # plantilla del .env (HOST_IP y DB_PASSWORD, no versionado)
│
├── backend/
│   ├── Dockerfile              # build Maven multi-stage -> eclipse-temurin:17-jre
│   ├── pom.xml
│   └── src/
│       ├── main/java/com/toolrent/backend/
│       │   ├── controllers/    # 10 controladores REST
│       │   ├── services/       # lógica de negocio
│       │   ├── repositories/   # Spring Data JPA
│       │   ├── entities/       # 9 entidades JPA
│       │   ├── dto/            # DTOs de reportes y kardex
│       │   ├── exceptions/     # FieldValidationException
│       │   └── security/       # SecurityConfig + CorsConfig
│       ├── main/resources/application.properties
│       └── test/               # 31 clases de test
│
└── frontend/
    ├── Dockerfile              # build Vite -> nginx:alpine
    ├── nginx.conf              # SPA fallback + proxy /api -> nginx-backend
    ├── vite.config.js          # proxy /api -> localhost:8081 en desarrollo
    └── src/
        ├── auth/keycloak.js    # configuración del cliente Keycloak
        ├── http-common.js      # instancia Axios + interceptor de token
        └── components/panel/   # inventory, client, loans, rates, kardex, reports
```

---

## Requisitos previos

**Para desarrollo local:**

- Java 17 (JDK)
- Node.js 20+
- PostgreSQL 14+ con una base de datos `toolrent_db`
- Keycloak 26 corriendo en `http://localhost:8080`

**Para despliegue con Docker:**

- Docker + Docker Compose
- PostgreSQL y Keycloak accesibles desde los contenedores en la IP definida en `HOST_IP`

---

## Configuración de Keycloak

Antes de levantar la aplicación es necesario tener configurado en Keycloak:

1. **Realm:** `toolrent-realm`
2. **Cliente público:** `toolrent-frontend`
   - Access Type: `public`
   - Standard Flow habilitado
   - Valid Redirect URIs: `http://localhost:5173/*` (desarrollo) y `http://HOST_IP:8070/*` (Docker)
   - Web Origins: los mismos orígenes
3. **Roles de realm:**
   - `administrator` — acceso completo (inventario, clientes, tarifas, kardex)
   - `employee` — acceso a préstamos, devoluciones y reportes

   Los nombres van en minúsculas, tal como están aquí: el backend distingue mayúsculas. El detalle está en [Permisos](#permisos).
4. **Usuarios** con alguno de esos roles asignados.

Los nombres de realm, URL y client id se pueden cambiar mediante las variables de entorno listadas más abajo.

---

## Ejecución en desarrollo

### 1. Base de datos

```bash
createdb -U postgres toolrent_db
```

Hibernate crea y actualiza las tablas automáticamente al arrancar (`spring.jpa.hibernate.ddl-auto=update`).

### 2. Backend

```bash
cd backend && ./mvnw spring-boot:run
```

En Windows:

```bash
cd backend && mvnw.cmd spring-boot:run
```

Queda escuchando en `http://localhost:8081`. Antes de arrancar hay que definir la variable de entorno `DB_PASSWORD` con la contraseña de PostgreSQL: no tiene valor por defecto y sin ella el backend no arranca. El resto de los valores de `application.properties` (host `localhost`, usuario `postgres`, Keycloak en `localhost:8080`) sirve para desarrollo sin cambios.

### 3. Frontend

```bash
cd frontend && npm install && npm run dev
```

Vite queda en `http://localhost:5173` y proxea `/api` hacia `http://localhost:8081`, por lo que el navegador no hace peticiones cross-origin en desarrollo. El proxy conserva la cabecera `Origin`, así que `http://localhost:5173` debe estar en `CORS_ALLOWED_ORIGINS` (viene por defecto).

Otros scripts disponibles:

```bash
npm run build
```

```bash
npm run preview
```

```bash
npm run lint
```

---

## Despliegue con Docker Compose

### 1. Definir las variables

Copiar `.env.example` como `.env` en la raíz del repositorio (está en `.gitignore`) y completar la contraseña de PostgreSQL y la IP de la máquina host — no `localhost`, ya que los contenedores deben poder alcanzar PostgreSQL y Keycloak:

```
HOST_IP=<IP_DE_TU_PC>
DB_PASSWORD=<clave_de_postgres>
```

### 2. Levantar los servicios

```bash
docker compose up --build
```

Esto construye e inicia 8 contenedores: 3 frontends, 3 backends y los 2 balanceadores.

### 3. Acceder

- Aplicación: `http://HOST_IP:8070`
- API a través del balanceador: `http://HOST_IP:8081/api/...`

### 4. Detener

```bash
docker compose down
```

> Las variables `VITE_*` se inyectan en **build time** (Vite las incrusta en el bundle), por lo que al cambiar `HOST_IP` hay que reconstruir las imágenes del frontend con `--build`.

---

## Variables de entorno

### Backend (`backend/src/main/resources/application.properties`)

| Variable | Por defecto | Descripción |
|----------|-------------|-------------|
| `DB_HOST` | `localhost` | Host de PostgreSQL |
| `DB_PORT` | `5432` | Puerto de PostgreSQL |
| `DB_NAME` | `toolrent_db` | Nombre de la base de datos |
| `DB_USERNAME` | `postgres` | Usuario de la base de datos |
| `DB_PASSWORD` | — (obligatoria) | Contraseña de la base de datos |
| `SERVER_PORT` | `8081` | Puerto del servidor Spring Boot |
| `KEYCLOAK_SERVER_URL` | `http://localhost:8080` | URL base de Keycloak |
| `KEYCLOAK_REALM` | `toolrent-realm` | Realm de Keycloak |
| `KEYCLOAK_CLIENT_ID` | `toolrent-frontend` | Client id |
| `FRONTEND_URL` | `http://localhost:8070` | URL del frontend |
| `CORS_ALLOWED_ORIGINS` | `http://localhost:5173,http://localhost:8070` | Orígenes del frontend permitidos, separados por coma. `compose.yml` la define a partir de `HOST_IP` |

### Frontend (build time, prefijo `VITE_`)

| Variable | Descripción |
|----------|-------------|
| `VITE_TOOLRENT_BACKEND_SERVER` | Host del backend (solo en producción) |
| `VITE_TOOLRENT_BACKEND_PORT` | Puerto del backend (solo en producción) |
| `VITE_KEYCLOAK_URL` | URL de Keycloak |
| `VITE_KEYCLOAK_REALM` | Realm de Keycloak |
| `VITE_KEYCLOAK_CLIENT_ID` | Client id de Keycloak |

En desarrollo `import.meta.env.PROD` es `false` y la `baseURL` de Axios queda vacía para que actúe el proxy de Vite; en producción se arma como `http://<VITE_TOOLRENT_BACKEND_SERVER>:<VITE_TOOLRENT_BACKEND_PORT>`.

---

## Modelo de dominio

| Entidad | Tabla | Descripción |
|---------|-------|-------------|
| `CategoryEntity` | `categories` | Categorías de herramientas |
| `ToolEntity` | `tools` | Herramienta (nombre, categoría, stock inicial/actual, valor de reposición, tarifa diaria, estado) |
| `ToolInstanceEntity` | `tool_instances` | Unidad física individual de una herramienta, con estado propio |
| `ClientEntity` | `clients` | Cliente (nombre, RUT, teléfono, email, estado) |
| `LoanEntity` | `loans` | Préstamo (cliente, herramienta, cantidad, fechas, tarifa diaria, estado) |
| `FineEntity` | `fines` | Multa asociada a un cliente y un préstamo |
| `DamageEntity` | `damages` | Daño reportado sobre una unidad, con flujo de evaluación y reparación |
| `RateEntity` | `rates` | Tarifas vigentes con historial por rango de fechas |
| `KardexMovementEntity` | `kardex_movements` | Movimiento de stock con `stock_before` / `stock_after` para auditoría |

### Estados y tipos

| Enum | Valores |
|------|---------|
| `ClientStatus` | `ACTIVE`, `RESTRICTED` |
| `ToolStatus` / `ToolInstanceStatus` | `AVAILABLE`, `LOANED`, `UNDER_REPAIR`, `DECOMMISSIONED` |
| `LoanStatus` | `ACTIVE`, `RETURNED`, `OVERDUE`, `DAMAGED` |
| `FineType` | `LATE_RETURN`, `DAMAGE_REPAIR`, `TOOL_REPLACEMENT` |
| `DamageType` | `MINOR`, `MAJOR`, `IRREPARABLE` |
| `DamageStatus` | `REPORTED`, `ASSESSED`, `REPAIR_IN_PROGRESS`, `REPAIRED`, `IRREPARABLE` |
| `RateType` | `RENTAL_RATE`, `LATE_FEE_RATE`, `REPAIR_RATE` |
| `MovementType` | `INITIAL_STOCK`, `LOAN`, `RETURN`, `REPAIR`, `DECOMMISSION`, `RESTOCK` |

---

## API REST

Los controladores usan dos prefijos según el módulo: `/api/v1/...` para los CRUD principales y `/api/...` para daños, kardex e instancias.

| Módulo | Base path | Endpoints destacados |
|--------|-----------|----------------------|
| Categorías | `/api/v1/categories` | CRUD completo |
| Herramientas | `/api/v1/tools` | CRUD, `POST /{id}/add-stock`, `PUT /{id}/decommission` |
| Instancias | `/api/tool-instances` | `GET /tool/{toolId}`, `/available`, `/stats`, reservar, devolver, reparar, dar de baja |
| Clientes | `/api/v1/clients` | CRUD, `GET /rut/{rut}`, `GET /exists/{rut}`, `PUT /{id}/status` |
| Préstamos | `/api/v1/loans` | CRUD, `PUT /{id}/return`, `/active`, `/overdue`, `/client/{id}/restrictions`, `/tool/{id}/availability`, `POST /validate-comprehensive`, `POST /generate-overdue-fines` |
| Multas | `/api/v1/fines` | CRUD, `PUT /{id}/pay`, `PUT /{id}/cancel`, `/unpaid`, `/overdue`, `/statistics`, `/client/{id}/total-unpaid` |
| Daños | `/api/damages` | `POST /report`, `PUT /{id}/assess`, `/start-repair`, `/complete-repair`, consultas por préstamo/herramienta/cliente/estado, estadísticas y `/dashboard-summary` |
| Tarifas | `/api/v1/rates` | CRUD, `/current/rental`, `/current/late-fee`, `/current/repair`, `/history/{type}`, `POST /calculate-repair` |
| Kardex | `/api/kardex-movements` | Registro de movimientos (`/initial-stock`, `/loan`, `/return`, `/decommission`, `/restock`, `/repair`), consultas por herramienta/tipo/rango de fechas, `/verify-consistency`, `/audit-report` |
| Reportes | `/api/v1/reports` | `/active-loans`, `/overdue-clients`, `/popular-tools`, `/summary` |

### Permisos

Toda la API exige un token de Keycloak. Sin token, o con uno vencido o alterado, responde `401`. Con un token sin el rol necesario, `403`. Cada controlador exige `administrator` por defecto y abre a `employee` solo las operaciones que necesita, con `@PreAuthorize`:

| Recurso | `employee` y `administrator` | Solo `administrator` |
|---------|------------------------------|----------------------|
| Préstamos | Ver, validar, crear, registrar devolución | Editar, eliminar, generar multas por atraso |
| Multas | Ver, revisar restricciones, pagar | Crear a mano, editar, anular, eliminar |
| Clientes | Ver | Crear, editar, cambiar estado, eliminar |
| Herramientas y categorías | Ver | Crear, editar, agregar stock, dar de baja, eliminar |
| Instancias | Ver | Cambiar estado, reservar, devolver, reparar, dar de baja, eliminar |
| Tarifas | Ver, calcular reparación | Crear, editar, desactivar, eliminar |
| Daños | Reportar, iniciar y completar reparación, consultar | Evaluar, estadísticas, irreparables, atrasados |
| Reportes | Ver | — |
| Kardex | — | Todo |

---

## Módulos del frontend

Tras el login, `AdminPanel` muestra las secciones según los roles del token:

| Sección | Id interno | Solo admin |
|---------|------------|:----------:|
| Inicio (dashboard) | `dashboard` | No |
| Gestión de Inventario | `inventario` | Sí |
| Préstamos y Devoluciones | `prestamos` | No |
| Gestión de Clientes | `clientes` | Sí |
| Tarifas y Montos | `tarifas` | Sí |
| Kardex y Movimientos | `kardex` | Sí |
| Reportes y Consultas | `reportes` | No |

Cada módulo sigue la misma organización: un componente contenedor, `components/` con la UI, `hooks/` con la lógica de datos (`useTools`, `useClients`, `useLoans`, `useFines`, `useRates`, `useKardex`, `useReports`) y `utils/` con constantes y cálculos.

---

## Tests

El backend incluye 31 clases de test (1.001 casos) que cubren controladores, servicios y repositorios de todos los módulos, y la seguridad de la API. Usan una base H2 en memoria, así que no necesitan PostgreSQL ni Keycloak.

`ApiSecurityTest` comprueba que ningún endpoint responde sin token, que un rol equivocado recibe `403` y que el correcto recibe `200`.

```bash
cd backend && ./mvnw test
```

Ejecutar una clase concreta:

```bash
cd backend && ./mvnw test -Dtest=LoanServiceTest
```

---

## Notas y limitaciones conocidas

- **Servicios externos:** `compose.yml` no levanta PostgreSQL ni Keycloak; deben existir previamente en el host.
- **Esquema por Hibernate:** no hay migraciones (Flyway/Liquibase); el esquema se deriva de las entidades con `ddl-auto=update`.
- **Dos endpoints sin uso que no funcionan:** `POST /api/v1/fines/` y `PUT /api/v1/loans/` responden `415`, porque Jackson no puede leer esas entidades (`@JsonManagedReference` sin su `@JsonBackReference`). Ninguna pantalla los llama: las multas las crea el backend al devolver un préstamo o al generar las de atraso.
- **Sin frontend para daños:** el módulo de daños está completo en el backend, pero el panel no expone todavía una sección propia para él.
