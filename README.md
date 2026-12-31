<div align="center">
<img src="docs/free-launcher/banner.png" alt="Free Launcher — Launcher automotriz y para moto" width="100%">
<br><br>
<a href="https://github.com/gagortega-collab/free-launcher/releases/latest"><img src="https://img.shields.io/github/v/release/gagortega-collab/free-launcher?color=EF4444&labelColor=0B1320&label=versi%C3%B3n&style=for-the-badge" alt="Última versión"></a>
<a href="https://github.com/gagortega-collab/free-launcher/releases"><img src="https://img.shields.io/github/downloads/gagortega-collab/free-launcher/total?color=22C55E&labelColor=0B1320&label=descargas&style=for-the-badge" alt="Descargas"></a>
<img src="https://img.shields.io/badge/Android-5.0%2B-38BDF8?labelColor=0B1320&logo=android&logoColor=white&style=for-the-badge" alt="Android 5.0+">
<a href="LICENSE"><img src="https://img.shields.io/github/license/gagortega-collab/free-launcher?color=F59E0B&labelColor=0B1320&label=licencia&style=for-the-badge" alt="GPL-3.0"></a>
<br><br>
<b>Español</b> · <a href="README.en.md">English</a> · <a href="https://github.com/gagortega-collab/free-launcher/releases/latest">Descargar último APK</a> · <a href="RELEASE.md">Guía de compilación</a>
</div>

---

**Free Launcher** es un launcher automotriz y para motocicleta **gratuito, sin anuncios y de código abierto (GPL-3.0)** en **Java puro**, personalizado para pantallas Android de carro (como Mazda 3 `1920 × 720` con perilla física **HMI Commander**) y celulares montados en manubrio de moto (como Lenovo Z5 horizontal `2246 × 1080` con notch).

Todos los temas vienen **100 % desbloqueados**, con foco principal en el tema **Cristal (Liquid Glass)**.

---

## ✨ Funciones principales

| Módulo | Qué incluye |
|---|---|
| 🗺️ **Mapa Híbrido (`Cristal`)** | **Google Maps SDK** con tráfico en vivo + estilo oscuro azul noche (`#0B1320`) + **Google Routes API v2** (polilínea coloreada por congestión y protección anti-cuota `> 45 m` y `≥ 20 s`), con **conmutación automática** (histéresis `3 s`) y respaldo **OpenStreetMap offline** + botón dedicado **`Ir a…`**. |
| 📷 **Fotomultas Colombia (`184` cámaras)** | Base offline + sincronización mensual en [`fotomultas_co.json`](fotomultas_co.json) para **Bogotá (SIMUR), Cundinamarca, Tolima y Boyacá**. Pool ligero de máximo 5 marcadores en `1000 m`, filtro de rumbo `> 45°`, borde luminoso palpitante (**ámbar `≤ 450 m`**, **rojo + pitido opcional si superas `límite + 3 km/h` o estás a `≤ 50 m`**, hasta pasar `+10 m`). |
| 🚦 **Pico y Placa Colombia** | Reglas offline + sincronización desde GitHub ([`pico_y_placa.json`](pico_y_placa.json)) para **Bogotá, Medellín, Cali, Bucaramanga, Cartagena, Barranquilla y Manizales** + festivos y retornos regionales. Perfiles independientes de **Carro y Moto** (incluye primer dígito para motos en Medellín) con píldora superior de borde animado. |
| 🍄 **Velocímetro Mario Bros. 3 (NES)** | Sprites pixel-art `Nearest Neighbor` (`4×` entero) que reaccionan en tiempo real a la velocidad GPS/OBD (`km/h` por defecto): Estatua Tanooki en semáforo (`> 8 s`), Mario Pequeño (`1–29`), Super Mario (`30–54`), Mario Fuego (`55–84`), Mario Hoja volando (`85–129`) y Mario Estrella (`≥ 130 km/h`). |
| 💬 **Mensajes estilo Android Auto** | Captura notificaciones de **WhatsApp**, **WhatsApp Business**, **Telegram** y **SMS** (usando WhatsApp como *Dispositivo vinculado*). Banner flotante Liquid Glass grande, lectura por voz (**TTS**), respuestas rápidas nativas vía `RemoteInput` sin abrir la app y pestaña persistente **Mensajes** con historial scrollable. |
| 🏍️ **Modo Carro & Moto adaptable** | Detección automática de pantalla compacta (`< 7.5"`), soporte de notch (`DisplayCutout`), panel de borde a borde con tipografía grande para lectura desde el manubrio, cuadrícula de Apps `4×3` sin solapamientos y pestaña **OBD** auto-oculta cuando no hay escáner conectado. |
| 📊 **Telemetría local y OTA** | Registro opcional de sesiones `.jsonl` en el dispositivo con sincronización segura a repositorio privado en GitHub (PAT configurado solo en Ajustes) y actualizaciones OTA directas desde **GitHub Releases**. |

---

## 🖼️ Identidad visual

<table>
<tr>
<td width="55%" align="center"><img src="docs/free-launcher/welcome-splash.png" alt="Pantalla de bienvenida Free Launcher"><br><sub><b>Pantalla de bienvenida animada</b> con logo protagonista y brillo rojo</sub></td>
<td width="45%" align="center"><img src="docs/free-launcher/icons-showcase.png" alt="Íconos Free Launcher"><br><sub><b>Íconos propios:</b> squircle, circular, adaptativo Android 8+ y notificación monocromática</sub></td>
</tr>
</table>

---

## 📥 Instalación y actualización

1. Descarga el APK firmado más reciente desde **[GitHub Releases](https://github.com/gagortega-collab/free-launcher/releases/latest)** (`free-launcher-x.y.z.apk`).
2. Habilita **Instalar apps desconocidas** en tu pantalla Android o celular e instala el APK.
3. Para actualizaciones futuras, abre **Ajustes → Acerca de → Buscar actualizaciones** dentro de la app.

### Configuración opcional de Google Maps (para compilar desde código)
El archivo `local.properties` está excluido de Git (`.gitignore`). Para compilar con Google Maps SDK + Routes API agrega tu clave restringida por paquete (`com.stradaos.launcher`) y huella SHA-1:

```properties
sdk.dir=C:\\Android
MAPS_API_KEY=TU_API_KEY_AQUI
```

Sin clave (o sin Google Play Services), el launcher compila y funciona normalmente usando **OpenStreetMap offline**. Consulta [`RELEASE.md`](RELEASE.md) para el paso a paso completo de compilación y firma con JDK 17.

---

## ⚖️ Licencia y atribución

**Free Launcher** se distribuye bajo licencia **[GPL-3.0](LICENSE)** y es un fork personalizado basado en **[StradaOS](https://github.com/lordnordic-debug/StradaOS)** (`lordnordic-debug`). Todo el mérito del motor base, temas originales, soporte OBD-II ELM327 y mapas offline corresponde al proyecto upstream.
