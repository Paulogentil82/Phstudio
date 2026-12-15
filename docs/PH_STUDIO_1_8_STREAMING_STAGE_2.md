# PH Studio — versão 1.8 em desenvolvimento (etapas 1 + 2)

Pacote cumulativo de código Kotlin para o PH Studio **1.7 / build 8**, base GitHub `20717311cc6ce0ecffaaa23187026f6616defcfd`. Não é um APK e não aumenta o versionamento, pois a versão 1.8 não está completa. Não altera assinatura, applicationId ou banco Room v4.

## Aplicação

Use uma cópia/branch do código atualizado 1.7, não o ZIP original da versão 1.0. Este pacote funciona tanto sobre o código 1.7 sem o patch anterior quanto sobre a etapa 1 original, sem precisar instalar os dois pacotes.

```powershell
py -3 .\apply_patch.py "C:\caminho\Phstudio" --check
py -3 .\apply_patch.py "C:\caminho\Phstudio"
```

O script confere os trechos do exportador e o versionamento. Para atualizar os arquivos da etapa 1, exige o SHA-256 exato da versão entregue anteriormente; divergências interrompem a aplicação. Faz backups locais dos arquivos substituídos. A aplicação é idempotente. A validação foi feita com fixtures dos três trechos de contexto, não com um checkout integral Android.

Na raiz do projeto:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

Em Linux/macOS, use `./gradlew`. Os testes instrumentados exigem dispositivo/emulador conectado. A instalação deve utilizar a assinatura compatível com as versões anteriores.

## Entregas desta etapa

| Componente | Situação |
|---|---|
| PNG incremental RGB 8/16-bit | Mantido e testado novamente |
| TIFF RGB16 sem compressão | Implementado e testado isoladamente até 200 MP |
| TIFF com múltiplas faixas (32 linhas) | Implementado e testado |
| Verificação TIFF | Cabeçalho, offsets, tamanhos de faixas e comprimento total |
| Verificação PNG | Estrutura integral de chunks, CRC, IEND e ausência de bytes extras; não descomprime pixels durante exportação |
| Orientações EXIF 1 a 8 | Mapeamento inteiro testado; integração Android preparada |
| Exportação regional JPEG SDR → PNG/TIFF | Integrada no patch; teste Android pendente |
| Ajustes de luz, cor, curvas, HSL, color grading e LUT | Reutilizam o motor float existente; integração Android pendente |
| JPEG como formato de saída, RAW, HDR, WebP | Streaming ainda pendente; caminho anterior preservado |

A nova rota é conservadora: JPEG baseline SDR sRGB, sem APP2/ICC/MPF ou APP1 não EXIF, Android 8+, exportação original, sem marca d'água, sem edição HDR, sem ajustes espaciais, máscaras, restauração, correções ópticas ou crop/geometria criativa. Em projetos que não atendem a esses critérios, todo o fluxo anterior continua ativo; nenhum ajuste é descartado para ativar streaming. As oito orientações EXIF são aplicadas fisicamente aos pixels, incluindo espelhamentos. As dimensões orientadas são conferidas contra o projeto. O TIFF novo, como o caminho SDR legado, não incorpora perfil ICC nem EXIF/GPS; produz RGB16 convencional, sem compressão. A saída TIFF não acrescenta informação ausente na fonte JPEG 8-bit; preserva a precisão intermediária dos ajustes.

O planejador limita faixas a 256 linhas e 1.048.576 pixels e usa uma estimativa conservadora de memória e espaço temporário. A memória interna do BitmapRegionDecoder (incluindo regiões verticais em fotos rotacionadas) não foi medida; a arquitetura não comprova memória constante ponta a ponta. Não há garantia de espaço em destino SAF externo. A verificação TIFF em execução não é checksum de pixels; a verificação PNG de chunks não é decodificação de zlib. Os testes independentes abaixo verificam os pixels.

## Resultados executados neste ambiente

Kotlin/JVM + Java ImageIO: TIFF 16-bit de uma/múltiplas faixas com igualdade exata de amostras; rejeição de truncamento; oito transformações EXIF contra referência rotulada; rejeição de PNG truncado, CRC inválido e dados extras; cancelamento TIFF; regressões isoladas PNG 8/16-bit e probe JPEG baseline.

Testes sintéticos TIFF com heap máximo JVM 64 MiB (dados em `verification/stage2_tiff_benchmarks.csv`):

| Dimensões | Pixels | Tempo de codificação | Arquivo (bytes) | Pico RSS (KiB) |
|---|---:|---:|---:|---:|
| 4000 × 3000 | 12.000.000 | 120 ms | 72.000.948 | 38.484 |
| 8192 × 6144 | 50.331.648 | 765 ms | 301.991.620 | 38.992 |
| 12000 × 9000 | 108.000.000 | 1073 ms | 648.002.452 | 38.868 |
| 16000 × 12500 | 200.000.000 | 1432 ms | 1.200.003.324 | 39.120 |

Cada arquivo foi lido por tifffile/NumPy independente (mapeamento de arquivo, leitura por faixas), com confirmação de todos os valores RGB de 16 bits, dimensões, orientação, offsets e comprimento. O pico RSS corresponde ao processo Java codificador; não inclui verificador Python, sistema operacional, decodificador Android nem motor fotográfico completo. Tempos correspondem à escrita local sintética sem fsync explícito, não ao tempo real de exportação do app. Arquivos grandes de teste foram removidos após verificação.

A etapa 1 também contém testes PNG grandes anteriores; ver `docs/PH_STUDIO_1_8_STREAMING_STAGE_1.md` e os arquivos de verificação originais. Foram acrescentados 4 métodos JUnit e 1 teste instrumentado nesta etapa, ainda não executados pela suíte Gradle Android. Os testes JVM independentes equivalentes foram executados acima. Não foram executados os 100 testes originais, nem compilado APK/AAB neste ambiente.

## Reprodução

```bash
kotlinc app/src/main/java/com/example/export/StreamingPngEncoder.kt app/src/main/java/com/example/export/StreamingTiffEncoder.kt app/src/main/java/com/example/export/ExifStripeMapping.kt verification/TiffVerification.kt -include-runtime -d ph18-tiff.jar
java -Xmx64m -Djava.awt.headless=true -jar ph18-tiff.jar
java -Xmx64m -Djava.awt.headless=true -jar ph18-tiff.jar 16000 12500 teste-200mp.tif
python verification/verify_large_tiff.py teste-200mp.tif 16000 12500
```

Para o verificador independente, instale NumPy e tifffile no ambiente de testes, se necessário. Reserve espaço para o TIFF sem compressão (200 MP ≈ 1,2 GB). Não é dependência do app Android.

## Limitações e próximos trabalhos

- Confirmar compilação Android e suíte integral, incluindo os dois testes instrumentados regionais.
- Medir decodificação regional com fotos reais em dispositivo e validar as oito orientações frente ao pipeline legado.
- Adicionar codificador JPEG incremental genuíno, armazenamento intermediário por tiles, efeitos espaciais com halo, máscaras, restauração, óptica e geometria criativa.
- Desenvolver e validar streaming RAW/DNG e HDR/Ultra HDR, incluindo interoperabilidade ISO 21496-1 independente.
- Melhorar diagnóstico, estimativas de recursos, exportação em lote e publicação de arquivos.
- Permissão de escrita no GitHub segue indisponível na integração anterior (403); não foi efetuado commit. O repositório foi consultado novamente e permanece no commit 1.7 indicado.
