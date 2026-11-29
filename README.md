# PokeCam — Proyecto 2

## Etapa 1: vista previa en vivo de la cámara trasera

Esta rama parte de la última fuente antes del primer fallo registrado de GitHub Actions: commit `2b8161af914ee52fb09320bb105c11303b780630`, que contiene el archivo `PokeCam-Codigo-Android (1).zip`. El primer run fallido fue el commit siguiente, `782f64e7dec3c8c4fec3406296a475bee7da21c8`, que añadió cambios del modo Luna. Se conserva el historial; no se reemplazó la rama `main` ni se tocó el repositorio separado de Cámara PRO.

Sobre esa base conocida se quitó captura de fotos, filtros, zoom, exposición y controles avanzados. Esta etapa solo usa CameraX `Preview` + `PreviewView` con la cámara trasera y el flujo estándar. Android solicita el permiso de cámara en tiempo de ejecución. La interfaz solo muestra una etiqueta mínima de PokeCam y mensajes de permiso/error. No usa sensores de orientación personalizados ni procesamiento de imagen.

### Alcance excluido de esta etapa

Sin perfiles ni filtros de color, Luna, HDR, controles de zoom, captura, shaders, `RenderEffect` ni permiso de Internet.

### Estado de verificación

GitHub Actions compiló el APK de diagnóstico firmado con clave debug y verificó paquete, etiqueta, permiso de cámara, ausencia de permiso de Internet y firma. La compilación no prueba el inicio de la app ni la vista previa en un teléfono físico; tampoco se ha probado la respuesta al movimiento, la orientación en el teléfono ni Play Protect.

Si Google Play Protect marca este APK como dañino, no lo instales ni desactives Play Protect. Solicita una revisión de Google Play Protect; no se cambiará la firma ni el empaquetado para evadir sus comprobaciones.

## Siguiente etapa

Solo después de probar la vista previa de esta etapa en el teléfono: añadir un único ajuste de color Natural en la vista en vivo. Sin captura, HDR, Luna ni controles de zoom en esa etapa.
