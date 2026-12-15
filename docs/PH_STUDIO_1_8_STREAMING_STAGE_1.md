# PH Studio — fundação 1.8 (etapa 1)

Implementação independente e parcial, preparada para o projeto Android existente **PH Studio 1.7 / build 8**.

- Repositório: `Paulogentil82/Phstudio`
- Base consultada: `20717311cc6ce0ecffaaa23187026f6616defcfd`
- Não é um APK nem um projeto Android completo. Não aplicar sobre o ZIP da versão 1.0.
- Não altera a assinatura, applicationId, banco Room, projetos, versão ou bibliotecas existentes.

## Aplicação no projeto

1. Extraia este pacote em uma pasta separada. Obtenha o código atualizado da versão 1.7 do GitHub ou AI Studio.
2. No terminal, com Python 3 instalado, execute primeiro a verificação de compatibilidade. No Windows, por exemplo:

```powershell
py -3 .\apply_patch.py "C:\caminho\Phstudio" --check
```

3. Se a verificação passar, aplique o patch:

```powershell
py -3 .\apply_patch.py "C:\caminho\Phstudio"
```

O script exige versionName 1.7, versionCode 8, e três trechos exatos do exportador atual. Se houver conflitos, ele interrompe antes das escritas. Cria backup de `ImageExporter.kt` como `ImageExporter.kt.ph18-backup` e não sobrescreve arquivos novos divergentes. Execute em uma cópia/branch de desenvolvimento.

4. Na raiz do projeto, compile e teste:

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
.\gradlew.bat :app:connectedDebugAndroidTest
```

Em Linux/macOS, substitua `gradlew.bat` por `./gradlew`. O segundo comando depende de dispositivo/emulador conectado. A instalação em dispositivo deve usar o mesmo pacote e configuração de assinatura das versões anteriores.

## O que foi entregue

- Codificador PNG RGB sRGB 8/16-bit que recebe apenas uma linha de pixels por vez, com filtro Sub, Deflate incremental, IDAT limitado a 64 KiB e CRC.
- Classificação conservadora de JPEG baseline SDR; rejeita APP2, APP1 não-EXIF, JPEG progressivo e outros casos que exigem tratamento adicional.
- Rota de exportação regional: JPEG baseline → PNG 8/16 bits, faixa por faixa, reutilizando o motor float do aplicativo. A rota é selecionada para fontes a partir de 24 MP ou se o estimador de memória da versão anterior indicar insuficiência, somente se todos os critérios de compatibilidade forem atendidos.
- Ajustes permitidos nesta rota: luz, cor, curvas, HSL, color grading e LUT. A ausência de LUT continua sendo tratada pelos controles existentes. Outros efeitos, recortes, óptica, restauração e máscaras ficam no caminho legado — nenhum ajuste é ignorado para ativar o streaming.
- Preflight conservador de memória e armazenamento, cancelamento por linha, limpeza de saída incompleta, verificação de dimensões e bit depth antes de publicação pelo exportador existente.
- Três testes JVM de codificação/probe, um teste instrumentado de integração regional a executar em Android, código independente de verificação e benchmarks reproduzíveis.

## Verificação executada

Os dois componentes independentes do Android (`StreamingPngEncoder` e `BaselineJpegProbe`) foram compilados e testados com Kotlin/JVM 1.9.0 e JDK 21. Houve round-trip exato por Java ImageIO de PNG 8-bit e 16-bit, verificação da classificação de JPEG baseline, rejeição de cabeçalhos ambíguos/truncados e testes de limites e cancelamento.

Com heap máximo de 64 MiB, o codificador isolado gerou arquivos PNG RGB 16-bit de 12, 50,33, 108 e 200 MP a partir de linhas sintéticas altamente compressíveis. Um verificador Python independente leu todos os chunks, confirmou CRCs, IHDR, IEND, fim do zlib, dimensões, profundidade e comparou todas as linhas com a referência. Veja `verification/large_image_benchmarks.csv` e `verification/large_image_verification.txt`.

Esses números NÃO representam desempenho do editor Android, da decodificação regional em hardware, de RAW/HDR ou de fotos reais. A integração Android foi verificada apenas quanto a sintaxe/tipos contra stubs locais mínimos; não houve build Gradle nem execução de Android. O script de aplicação foi testado com um fixture contendo os trechos de contexto reais; os três trechos também foram conferidos na fonte da versão 1.7 no GitHub.

## Limites explícitos

- JPEG original SDR baseline, orientação EXIF normal/indefinida, sRGB, sem metadados XMP/APP2, Android 8+. Essa política conservadora exclui inclusive alguns JPEGs SDR comuns com ICC ou XMP. Não há suporte declarado para JPEGs de 200 MP reais ainda.
- Sem exportação JPEG, TIFF, WebP, RAW/DNG ou Ultra HDR em streaming nesta etapa. O exportador anterior permanece disponível com seus limites existentes.
- Sem suporte streaming a efeitos espaciais, máscara, geometria ou restauração. Esses casos seguem o caminho antigo integralmente, não são descartados.
- A memória interna do `BitmapRegionDecoder` é dependente da plataforma e precisa de medição em Android. Não afirmar que o pipeline inteiro tem memória constante.
- O estimador de disco considera o arquivo temporário corrente, não garante espaço em um volume de destino SAF externo. O comportamento de publicação/cópia do exportador anterior permanece.
- A verificação durante a exportação checa IHDR e sua CRC. A verificação externa integral pertence aos testes independentes fornecidos.
- O script não aumenta `versionCode` ou `versionName`: a fase 1.8 ainda não está concluída. Compilação Android, execução dos 100 testes de regressão, teste em dispositivo e integração com codecs restantes são pendências.

## Reprodução dos benchmarks (opcional)

Em ambiente com `kotlinc`, Java e Python 3, compile os arquivos independentes:

```bash
kotlinc app/src/main/java/com/example/export/StreamingPngEncoder.kt app/src/main/java/com/example/export/BaselineJpegProbe.kt verification/EncoderVerification.kt -include-runtime -d ph18-verify.jar
java -Xmx64m -Djava.awt.headless=true -jar ph18-verify.jar
java -Xmx64m -Djava.awt.headless=true -jar ph18-verify.jar 16000 12500 teste-200mp.png
python verification/verify_large_png.py teste-200mp.png 16000 12500
```

O arquivo de teste de 200 MP foi removido depois da verificação para não inflar este pacote.
