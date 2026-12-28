# RegisCar 360

Aplicativo companheiro open-source de **Câmeras 360° & DVR** para centrais multimídia Android automotivas (K4811 / NWD / Lelong LE-6321 e compatíveis com `com.ivicar.avm`).

## Funcionalidades
- **Reprodutor DVR com Zoom nos 4 Quadrantes:** lê automaticamente as gravações `.ts` / `.mp4` do pendrive (`/storage/udisk/ivicar/video/` e armazenamento interno), permite ampliar individualmente **Frontal, Traseira, Esquerda ou Direita**, avançar `1x / 2x / 4x`, capturar frame em foto e **Proteger Evidências** em `/sdcard/RegisCar/360_evidencias/` para nunca serem apagadas pelo loop do DVR.
- **Download Direto no Celular via QR Code (Wi-Fi):** servidor HTTP embutido (porta `8766` com PIN de sessão e suporte a streaming `HTTP Range`) para assistir e baixar vídeos/fotos do carro direto para o celular sem precisar remover o pendrive.
- **Editor de Placa Mercosul 3D:** personaliza `/sdcard/3603D/plate.jpg` com a placa real do seu veículo no formato exato do modelo 3D do `360 Panoramic`, com backup e restauração em 1 toque.
- **Modo Câmera Ao Vivo (Camera2 API):** detecta todas as câmeras expostas pelo hardware Android (`cameraserver`), abre preview ao vivo, captura fotos e integra atalho em 1 toque para o `360 Panoramic` nativo.
- **Atualização OTA pelo GitHub:** verifica e instala novas versões diretamente pelo app ou pela Central Unificada do RegisCar Launcher.

## Licença
MIT License.
