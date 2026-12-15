# PH Studio 1.9

A branch parte de b74b4d6, candidata ao encerramento do ciclo 1.8. A linha 1.8 segue em dev/1.8-streaming, com os resultados registrados em PH_STUDIO_1_8_VALIDATION.md. A versao de distribuicao conserva 1.7 (8) enquanto os criterios de aceite da 1.8 estiverem pendentes.

## Primeira entrega

- Implementar leitura e gravacao em disco para as etapas HDR que ainda materializam os planos completos. Preservar as estatisticas globais antes do mapeamento tonal.
- Comparar os resultados da rota em disco com a rota integral para os mesmos ajustes, incluindo picos luminosos, transicoes entre faixas e cancelamento.
- Ampliar o suporte RAW em fluxo para DNG com JPEG sem perdas em tiras com limites de tamanho validados antes da alocacao.
- Medir tempo, pico de memoria e espaco temporario em exportacoes no Android. Usar as mesmas quatro resolucoes para comparar com a linha 1.8.

A validacao de salvamento na Galeria e as medicoes fisicas de 12, 50, 108 e 200 MP ficaram adiadas. A promocao de uma versao de distribuicao exige esses resultados e um build com a chave de upload do projeto.

## Ultra HDR em faixas

A nova rota usa um ativo HDR mesclado e persistido, modo HDR, primarias sRGB, resolucao original e pelo menos 12 MP. Projetos com geometria, ajustes criativos, marca d'agua ou contraste local usam a rota anterior. O exportador calcula picos globais, codifica o JPEG base por linhas e amostra o mapa alinhado em ate 1024 pixels no lado maior. O empacotamento produz MPF, XMP e ISO 21496-1. O teste no Galaxy S25 Ultra confirmou as dimensoes do JPEG e a leitura do mapa de ganho em uma imagem de 129 × 95 processada em tres faixas.

### Geometria e ajustes globais

A rota Ultra HDR aceita ajustes globais de luz, cor, curvas, HSL, color grading e LUT, alem de recorte e geometria. Um pico global mantem a base criativa consistente entre as faixas. A geometria usa um raster intermediario em disco e Lanczos-3 com faixa estendida. O JPEG base e o mapa de ganho usam a mesma imagem transformada. Efeitos espaciais, detalhe, mascaras, restauracao e correcoes opticas ainda usam a rota anterior. O teste de dispositivo inclui contraste, rotacao de 90 graus, espelhamento e dimensoes coincidentes do JPEG e do mapa.

### Correcao optica

Ultra HDR em faixas aceita compensacao de vinheta com coordenadas globais, distorcao de lente e aberracao cromatica lateral. O teste JVM compara Lanczos em disco e em memoria com amostras HDR acima de 1.0. O teste no Galaxy S25 Ultra combina as tres correcoes com contraste, rotacao e espelhamento. A remocao de franjas continua na rota anterior.

### Mascaras manuais e restauracao

A rota Ultra HDR em faixas aplica mascaras manuais e patches de restauracao ja gravados no projeto. As coordenadas sao globais e a nitidez local usa halo cumulativo. Mascaras de IA e desfoque de fundo permanecem na rota anterior. O teste JVM compara o gradiente e a nitidez pixel a pixel com a rota integral. O teste no Galaxy combina um gradiente com um patch que atravessa faixas e confirma a leitura do mapa de ganho exportado.

### Efeitos e detalhe

A exportacao Ultra HDR em faixas inclui os efeitos espaciais e a reducao de ruido e nitidez. A sobreposicao soma os raios das etapas que filtram os resultados anteriores. Quando esse halo nao cabe no limite por faixa, o exportador seleciona a rota anterior. A comparacao JVM com a rota integral inclui claridade, desembaçamento, granulado, reducao de ruido e nitidez. O Galaxy S25 Ultra abriu o JPEG produzido com esses ajustes e reconheceu seu mapa de ganho.

### Mascaras de IA e desfoque de fundo

A exportacao por faixas usa as mascaras de IA salvas no projeto. O halo inclui o refinamento guiado, as duas passagens do desfoque e a nitidez local, somados por camada. Se a sobreposicao exceder o limite da faixa, a exportacao segue pela rota anterior. O teste no Galaxy usou uma mascara de IA persistida com alfa sintetico, suavizacao das bordas e desfoque de fundo. A comparacao JVM com a rota integral inclui desfoque numa mascara manual.

### DNG JPEG sem perdas

A exportacao RAW em fluxo reconhece DNG Compression=7 (JPEG lossless SOF3) em tiras independentes, com 8 a 16 bits, orientacao normal, sem recorte do sensor ou opcodes. Cada tira tem limite de 1.048.576 amostras e 3 MiB comprimidos, alem do limite de tamanho descompactado. O cabeçalho JPEG e validado antes de alocar amostras acima do limite. DNG com JPEG sem perdas em mosaicos TIFF ou tiras maiores segue na rota anterior.

No Galaxy S25 Ultra, o teste gerou um Bayer de 14 bits com 125 tiras de JPEG sem perdas. Comparou amostras cruas ao cruzar duas tiras, confirmou a selecao da rota em fluxo pelo exportador e validou a saida PNG de 4000 x 3000 pixels. A imagem de teste e sintetica.

### Reducao de ruido RAW

A rota por faixas aceita a reducao de ruido de luminancia e cor, inclusive o ajuste padrao. O filtro preserva a linha original de sobreposicao antes de atualizar a faixa, para que o resultado na emenda nao dependa da ordem de processamento. A regressao JVM compara amostras em ambos os lados da linha 128. O Galaxy S25 Ultra exportou o DNG de 12 MP com a configuracao RAW padrao.
