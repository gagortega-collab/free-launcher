# Guía de Releases — `free-launcher`

Checklist paso a paso para sincronizar cambios del proyecto original (**StradaOS**), compilar el APK firmado y publicar una nueva versión en **`gagortega-collab/free-launcher`** para que la pantalla del carro se actualice automáticamente por internet.

> **Nota de uso con Antigravity:** para lanzar una versión nueva, basta con pedir:
> *"Sigue `RELEASE.md` para publicar la versión `X.Y.Z`"*.

---

## Datos fijos del proyecto

| Campo | Valor |
|---|---|
| Repositorio propio (`origin`) | `https://github.com/gagortega-collab/free-launcher` |
| Repositorio original (`upstream`) | `https://github.com/lordnordic-debug/StradaOS` |
| JDK 17 | `C:\Java\jdk-17*` |
| Android SDK | `C:\Android` |
| Llave de firma (`.jks`) | `C:\Users\CEDOC\.android\free-launcher-release.jks` *(NO subir a Git)* |
| Credenciales de firma | `C:\Users\CEDOC\.android\free-launcher-signing.txt` *(NO subir a Git)* |
| APK de salida | `app/build/outputs/apk/release/free-launcher-<version>.apk` |
| Reglas Pico y Placa | `pico_y_placa.json` (raíz) y `app/src/main/assets/pico_y_placa.json` |

> **Importante:** respalda `free-launcher-release.jks` y `free-launcher-signing.txt` fuera del PC. Si pierdes esa llave, Android no permitirá instalar actualizaciones encima sin desinstalar la app y perder tus ajustes.

---

## Paso 1 — (Opcional) Traer novedades de StradaOS original

```powershell
git status
git fetch upstream
git merge upstream/main
```

Si hay conflictos (normalmente en `Main.java`, `Prem.java`, `Updates.java` o `app/build.gradle`), resuélvelos conservando:
- Todos los temas desbloqueados (`Prem.free` → `known(id)` y `premiumUnlocked` → `Prem.known(id)`).
- Nombre `free-launcher` en `app/build.gradle` y `AndroidManifest.xml`.
- `OWNER = "gagortega-collab"`, `REPO = "free-launcher"` y `free-launcher-<version>.apk` en `Updates.java`.
- Integración de `MarioSpeedometerView` y `PicoYPlaca` en `Cristal.java` y `Main.java`.

---

## Paso 2 — (Opcional) Actualizar reglas de Pico y Placa

Si hubo rotación semestral o cambio de decreto:
1. Actualiza `pico_y_placa.json` (raíz) y cópialo a `app/src/main/assets/pico_y_placa.json`.
   - *(Si solo cambia `pico_y_placa.json` y no el código Java, basta con hacer `git push`: las pantallas descargan el archivo nuevo automáticamente cada 24 h sin necesidad de reinstalar el APK).*

---

## Paso 3 — Subir versión y notas

1. En `app/build.gradle`, incrementa ambos valores:
   ```groovy
   versionCode <anterior + 1>
   versionName '<X.Y.Z>'
   ```
2. Actualiza `update.json` en la raíz con la nueva versión, notas y enlaces:
   ```json
   {
     "version": "X.Y.Z",
     "notes": "# free-launcher X.Y.Z\n\n- Detalle de cambios...",
     "url": "https://github.com/gagortega-collab/free-launcher/releases/tag/vX.Y.Z",
     "apk": "https://github.com/gagortega-collab/free-launcher/releases/download/vX.Y.Z/free-launcher-X.Y.Z.apk"
   }
   ```

---

## Paso 4 — Commit y Push

```powershell
git add -A
git commit -m "Release vX.Y.Z: resumen breve"
git push origin main
```

---

## Paso 5 — Compilar APK firmado (`release`)

*(Confirmar antes de compilar si se realizaron cambios visuales grandes).*

```powershell
$jdk = (Get-ChildItem "C:\Java" -Directory -Filter "jdk-17*")[0].FullName
$cfg = @{}
Get-Content "$env:USERPROFILE\.android\free-launcher-signing.txt" | ForEach-Object {
    $k, $v = $_ -split '=', 2
    $cfg[$k] = $v
}
$env:JAVA_HOME = $jdk
$env:ANDROID_HOME = "C:\Android"
$env:Path = "$jdk\bin;C:\Android\platform-tools;$env:Path"
$env:STRADAOS_KEYSTORE = $cfg['KEYSTORE']
$env:STRADAOS_KEYSTORE_PASSWORD = $cfg['PASSWORD']
$env:STRADAOS_KEY_ALIAS = $cfg['ALIAS']
$env:STRADAOS_KEY_PASSWORD = $cfg['PASSWORD']

.\gradlew.bat assembleRelease --no-daemon
```

Salida esperada: `app/build/outputs/apk/release/free-launcher-X.Y.Z.apk`.

---

## Paso 6 — Publicar el Release `vX.Y.Z` en GitHub

```powershell
$ver = "X.Y.Z"
$apk = Get-Item "app/build/outputs/apk/release/free-launcher-$ver.apk"
$notes = "# free-launcher $ver`n`n- Resumen de cambios..."

$out = "protocol=https`nhost=github.com`n`n" | git credential fill
$pw = ($out | Select-String '^password=').Line -replace '^password=',''
$h = @{
    Authorization = "token $pw"
    "User-Agent" = "free-launcher-release"
    Accept = "application/vnd.github+json"
}

$body = @{
    tag_name = "v$ver"
    target_commitish = "main"
    name = "free-launcher $ver"
    body = $notes
    draft = $false
    prerelease = $false
} | ConvertTo-Json -Depth 3

$rel = (Invoke-WebRequest -Uri "https://api.github.com/repos/gagortega-collab/free-launcher/releases" `
    -Method Post -Headers $h -Body ([Text.Encoding]::UTF8.GetBytes($body)) `
    -ContentType "application/json; charset=utf-8" -UseBasicParsing).Content | ConvertFrom-Json

$uploadUrl = ($rel.upload_url -replace '\{\?name,label\}','') + "?name=" + [Uri]::EscapeDataString($apk.Name)
$asset = (Invoke-WebRequest -Uri $uploadUrl -Method Post -Headers $h -InFile $apk.FullName `
    -ContentType "application/vnd.android.package-archive" -UseBasicParsing).Content | ConvertFrom-Json

"RELEASE=$($rel.html_url)"
"ASSET=$($asset.browser_download_url)"
```

---

## Paso 7 — Verificación final

1. Confirma que `https://github.com/gagortega-collab/free-launcher/releases/tag/vX.Y.Z` muestra el archivo **`free-launcher-X.Y.Z.apk`**.
2. Confirma que `update.json` en `main` coincide con `"version": "X.Y.Z"`.
3. En la pantalla del Mazda (con Wi-Fi / hotspot), ve a **Ajustes → Acerca de → Buscar actualizaciones** (o espera la comprobación automática).
