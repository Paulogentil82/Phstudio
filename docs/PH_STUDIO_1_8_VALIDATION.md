# PH Studio 1.8 — validação de desenvolvimento

Branch baseada em 20717311cc6ce0ecffaaa23187026f6616defcfd. Os documentos das etapas 1 e 2 registram o escopo original do pacote. Esta página descreve a integração posterior. Os artefatos de depuração usam a versão 1.7 (8) e o applicationId existente.

## Build

Use o wrapper Gradle 9.3.1, plataforma Android 36.1, Build Tools 36.0.0, NDK 28.2.13676358 e CMake 3.22.1. O encoder jpge usa a revisão 92cb85398975de03581a57a2e61a9d4f54b37703 e conserva os avisos de licença upstream. Configure a chave de depuração esperada pelo projeto e execute testDebugUnitTest, assembleDebug, bundleDebug e assembleDebugAndroidTest. No Windows, configure java.io.tmpdir dos processos Test para um diretório curto e gravável quando o SQLite do Robolectric atingir o limite de caminhos.

## Implementação e limites

- Exportação regional de JPEG baseline SDR para JPEG incremental, PNG RGB8/RGB16 e TIFF RGB16. A rota cobre orientação EXIF, máscaras manuais, restauração por patches confirmados, correções ópticas e transformação geométrica por Lanczos sobre intermediário RGB float em disco. Defringe usa um halo de quatro linhas.
- JPEG progressivo, fontes com ICC/MPF/XMP, máscaras de IA, desfoque de fundo e detalhe usam a rota anterior. O teto da rota regional é de 220 milhões de pixels. A estimativa de heap cobre os buffers gerenciados da rota e o Logcat da versão debug registra amostras de heap, espaço inicial, bytes e duração. O pico nativo do decodificador regional requer medição em dispositivo.
- Desenvolvimento por faixas para DNG seekable de 8/16 bits, em strips sem compressão, com pixels Bayer ou Linear DNG RGB e orientação normal. A rota atual exige resolução original, sem recorte do sensor, redução de ruído RAW ou balanço automático. JPEG lossless em DNG, mosaicos TIFF, outros RAW e HDR a partir de RAW seguem o processamento anterior.
- A exportação Ultra HDR grava os JPEGs e empacota MPF, XMP e ISO 21496-1 com cópia em blocos. O processamento HDR e a geração do mapa ainda mantêm buffers de imagem em memória. O libultrahdr 1.5.1 decodificou o arquivo de teste com XMP habilitado e desabilitado, produzindo a mesma saída RGBA half-float de 64 × 64. No Galaxy S25 Ultra (API 37), o Skia leu mapas ISO com um e tres canais com XMP desabilitado. O teste RGB confirmou os limites 2, 4 e 8. A variante .devvalidation passou nos cinco testes instrumentados.

## Benchmark local do JPEG incremental

JPEG qualidade 92, JBR com limite de heap de 48 MiB. A entrada é RGB em disco, derivada de uma fotografia de 200 MP. As três dimensões menores são recortes centrais. O tempo inclui leitura das linhas e gravação JPEG. O ImageIO confirmou dimensões e decodificou amostras nas quatro saídas.

| Dimensões | Pixels | Codificação (ms) | Saída (bytes) | Pico dos pools JVM (MiB) |
|---|---:|---:|---:|---:|
| 4000 × 3000 | 12.000.000 | 175 | 1.133.884 | 3 |
| 8160 × 6120 | 49.939.200 | 555 | 3.895.045 | 3 |
| 12000 × 9000 | 108.000.000 | 1060 | 7.661.749 | 4 |
| 16320 × 12240 | 199.756.800 | 2001 | 14.937.241 | 4 |

Foto de Ganesh Mohan T. [Samsung Galaxy S24 02.jpg no Wikimedia Commons](https://commons.wikimedia.org/wiki/File:Samsung_Galaxy_S24_02.jpg).

PNG e TIFF também foram executados nos quatro tamanhos com padrões sintéticos e limite de heap de 48 MiB. O ImageIO verificou pixel a pixel amostras PNG de 8/16 bits e TIFF de 16 bits. As exportacoes completas, as metricas de RAM nativa e a conferencia manual da Galeria seguem pendentes. O build de distribuição depende da chave de upload configurada.

Os efeitos SDR usam coordenadas globais e halo conforme o filtro. O mapeamento tonal HDR percorre faixas de linhas com um pico global, reutilizando o buffer de trabalho para a sa�da HDR. A origem linear, a sa�da SDR e o contraste local ainda podem exigir buffers integrais.
