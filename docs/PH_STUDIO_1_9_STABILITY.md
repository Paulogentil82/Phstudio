# Correcao de estabilidade da 1.9

No Galaxy S25 Ultra, o log de crash do PH Studio confirmou OutOfMemoryError durante a renderizacao HDR no editor. Os casos registrados envolveram imagens de 3392 x 1908 e 4000 x 2252 px. O limite JVM informado pelo Android era de 512 MiB.

A previa HDR agora tem limite adaptativo de memoria e lado maior de ate 1440 px. A leitura de ativos HDR mesclados amostra apenas os pixels da previa. A decodificacao do JPEG base e do mapa de ganho usa amostragem limitada. O editor serializa as renderizacoes, separa as chaves de cache RAW rapido e de alta qualidade e apresenta um aviso se uma operacao falhar por falta de memoria. A inspecao de JPEG na importacao e na abertura limita a leitura compactada a 32 MiB. Arquivos maiores podem exigir uma futura inspecao de metadados por fluxo.

No Galaxy, a regressao importou um JPEG Ultra HDR sintetico de 4000 x 2252 px, abriu o editor, confirmou a previa HDR e aplicou ajustes consecutivos de contraste. O teste concluiu sem encerramento do processo. A suite instrumentada registrou nove aprovados e um pulado por tela bloqueada (o teste visual da Galeria). Os 113 testes JVM passaram, e os pacotes APK e AAB debug foram recompilados. O arquivo de foto original continua disponivel para exportacao na resolucao original.
