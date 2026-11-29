# PokeCam — Project 2

This branch is a clean restart from the existing repository history. The earlier sources and commits remain unchanged on `main` and in the parent history; Project 1 (Cámara PRO) is a separate repository and is not modified.

## Stage 1: rear-camera live preview

The only camera feature is a live preview from the rear camera using CameraX `Preview` + `PreviewView` and the standard camera pipeline. The stream is expected to update as the phone moves. Android's runtime camera permission is requested. The only UI overlay is a small PokeCam/status label and minimal permission/error messaging.

No color profiles or filters, Luna, HDR, zoom controls, image capture, shaders, `RenderEffect`, or internet permission are included.

GitHub Actions builds a debug-signed diagnostic APK and checks APK identity, camera permission, absence of internet permission, and signature. A successful CI build is not a physical-device test: camera launch, motion response, orientation, and Play Protect remain untested on the phone.

If Google Play Protect labels this APK harmful, **do not install it and do not disable Play Protect**. Request Google Play Protect review; no signature or packaging changes are made to bypass its checks.

## Next stage

Stage 2, only after Stage 1 is verified on-device: add just a Natural color-rendering adjustment to the live preview. No capture, HDR, Luna, or zoom controls in that stage.
