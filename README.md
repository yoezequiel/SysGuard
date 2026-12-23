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
| Panel | `/sg [reload\|lang\|maintenance]` |
| Staff | `/staffmode` `/vanish` `/freeze` `/sc` `/stafflist` |
| Sanciones | `/punish` `/ban` `/tempban` `/ipban` `/unban` `/mute` `/tempmute` `/unmute` `/kick` `/warn` `/unwarn` |
| Información | `/history` `/note` `/alts` `/whois` |
| Reportes | `/report` `/reports` `/helpop` |
| Inspección | `/invsee` `/endersee` `/clearinv` `/cps` |
| Chat | `/chat [clear\|mute\|slow]` `/spy` `/broadcast` |
| Utilidad | `/stp` `/shere` `/gm` `/fly` `/heal` `/feed` `/god` `/speed` |

`/stp` y `/shere` usan el permiso `sysguard.teleport`.

### Permisos
- OP tiene todo. `/report` y `/helpop` son para cualquier jugador.
- `sysguard.helper`: conjunto para moderadores (sin administración, IPs ni sanciones permanentes).
- `sysguard.*`: todo.
- `sysguard.weight.<n>`: jerarquía. No se puede actuar sobre alguien de rango igual o superior.
- `sysguard.exempt`: inmune al staff.
- `sysguard.invsee.modify`: sin él, los inventarios ajenos son de solo lectura.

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
