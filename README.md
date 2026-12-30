# SysGuard

Plugin de herramientas para staff en Paper, con menús y comandos. Idiomas: español e inglés.

## Instalación
1. Copia `build/libs/SysGuard-1.0.0.jar` en `plugins/`.
2. Arranca el servidor y ajusta `plugins/SysGuard/config.yml`.
3. Abre el panel con `/sg`.

Idioma: `language: es|en` en `config.yml` (y `/sg reload`), `/sg lang en`, o el botón del menú.

## Comandos (el permiso es `sysguard.<comando>`)
| Área | Comandos |
|---|---|
| Panel | `/sg [reload\|lang\|maintenance\|restore]` |
| Staff | `/staffmode` `/vanish` `/freeze` `/sc` `/stafflist` |
| Cárcel | `/jail` `/unjail` `/setjail` `/deljail` |
| Sanciones | `/punish` `/ban` `/tempban` `/ipban` `/unban` `/mute` `/tempmute` `/unmute` `/kick` `/warn` `/unwarn` |
| Información | `/history` `/note` `/alts` `/whois` |
| Reportes | `/report` `/reports` `/helpop` |
| Desconectados | `/offline [página]` `/pending <jugador> [cancel]` |
| Inspección | `/invsee` `/endersee` `/clearinv` `/cps` |
| Chat | `/chat [clear\|mute\|slow]` `/spy` `/broadcast` |
| Utilidad | `/stp` `/shere` `/gm` `/fly` `/heal` `/feed` `/god` `/speed` |

`/stp` y `/shere` usan el permiso `sysguard.teleport`.

### Permisos
Compatible con LuckPerms.
- OP tiene todo. `/report` y `/helpop` son para cualquier jugador.
- `sysguard.helper`: conjunto para moderadores (sin administración, IPs ni sanciones permanentes).
- `sysguard.*`: todo.
- `sysguard.weight.<n>`: jerarquía (ver abajo).
- `sysguard-exempt.punish`: inmune al staff. `sysguard-exempt.spy` y `sysguard-exempt.alerts`: fuera de spy
  y de las alertas. Van aparte para que el comodín `sysguard.*` de LuckPerms no los conceda.
- `sysguard.invsee.modify`: sin él, los inventarios ajenos son de solo lectura, también los de desconectados.

## Cárcel
1. Ve a la celda y ejecuta `/setjail` (o el botón del menú).
2. `/jail <jugador> [duración] <motivo>` o desde `/punish`. `/unjail <jugador>` libera; `/deljail` borra la cárcel.

El preso no lee ni escribe en el chat, no usa comandos (salvo los de `jail.allowed-commands`), no puede salir del
radio y se le guardan inventario y armadura, que recupera al terminar. Por defecto solo cuenta el tiempo conectado.
Los mensajes de entrada, salida y muerte del juego, y los que otros plugins envíen directamente, sí le llegan.

## Jugadores desconectados
`/offline` (o el botón del panel y del menú de jugadores) los lista del más reciente al más antiguo. Solo aparecen
quienes han entrado con SysGuard instalado.

| Sobre un desconectado | Qué pasa |
|---|---|
| Sanciones, historial, notas, alts, whois | Igual que conectado. La advertencia se le muestra al volver. |
| `/invsee` `/endersee` | Foto tomada cuando se desconectó. Con `sysguard.invsee.modify` se puede editar y los cambios se aplican al entrar. |
| `/stp` | Vas al punto donde se desconectó. |
| `/freeze` | Queda congelado al entrar. |
| `/clearinv` `/heal` `/feed` `/gm` `/shere` `/sg restore` | Queda pendiente y se aplica al entrar. |

Las acciones pendientes se ven y cancelan con `/pending <jugador>` o desde su menú. Si al entrar está preso, en modo
staff o muerto, siguen pendientes hasta otra conexión. `/kick`, `/cps`, `/fly`, `/god` y `/vanish` requieren que esté
conectado. La foto se guarda en `offline/<uuid>.yml`: no existe hasta que el jugador se desconecte una vez.

Una edición offline queda en `offline/edits/<uuid>.yml` y se aplica al entrar, antes que la cárcel o cualquier
acción pendiente. Es de solo lectura si está preso, si otra persona lo está editando o si la foto puede estar
desactualizada porque el servidor se apagó con él dentro. Si estuvo conectado sin que se aplicara, se descarta.

## Tiempos en el menú
Cada sanción con duración ofrece dos tiempos recomendados y uno manual. Edítalos en
`punishments.suggested-durations` o en `durations` de cada plantilla.

## Mensajes a jugadores y Discord
Pon tu invitación en `punishments.discord-url` (config.yml). Los avisos de ban, silencio, expulsión, advertencia,
congelado y mantenimiento están en la sección `notice` de `lang/es.yml` y `lang/en.yml`, y son editables línea a línea.
En las pantallas de desconexión Minecraft no permite clics; en el chat el enlace sí es clicable.

## Inventarios del modo staff
Mientras está activo, el inventario se guarda en `staffmode/<uuid>.yml`. Al restaurarlo, el archivo pasa a
`staffmode/backups/` (las últimas `staffmode.backups` copias por jugador).
`/sg restore <jugador>` las lista y `/sg restore <jugador> <número>` repone inventario y experiencia
(requiere `sysguard.admin`). Lo que el jugador llevaba se copia antes, así que se puede deshacer.
Restaurar una copia antigua puede duplicar objetos que el jugador haya guardado en cofres desde entonces.

## Jerarquía (weights)
Nadie puede afectar con SysGuard a alguien de **peso superior**. Sin permiso de peso se tiene 0, el más bajo.
Con el mismo peso sí pueden afectarse (cámbialo con `weights.equal-can-affect: false`).

    /lp group mod permission set sysguard.weight.10 true
    /lp group admin permission set sysguard.weight.20 true

Cubre sanciones y su retirada, cárcel, freeze, inventarios, `/gm`, `/fly`, `/heal`, `/god`, vanish sobre otro, notas
y el control del chat. No cubre `/stp` (solo te mueve a ti) ni comandos de otros plugins.

## Archivos
- `config.yml`: funciones, herramientas, plantillas de sanción, menús, alertas y sonidos.
- `lang/es.yml`, `lang/en.yml`: todos los textos (formato MiniMessage).
- `data.db`: sanciones, reportes, notas y jugadores (SQLite).
- `logs/actions.log`: auditoría. Webhook de Discord opcional en `audit.discord-webhook`.

## Compilar (JDK 25)
    ./gradlew build

## Actualizar a una nueva versión de Minecraft
1. Cambia `latestApi` en `gradle.properties`.
2. `./gradlew build` compila también contra esa API y avisa de lo que se vaya a eliminar.
3. Lo que suele cambiar entre versiones está en `Compat.java`.

No subas `minimumApi` salvo que quieras dejar de soportar versiones antiguas.

## Compatibilidad
Probado en Paper 1.18.2, 1.21.11 y 26.4.1 (build 85, alpha). No soporta Folia ni comparte
sanciones entre varios servidores.
