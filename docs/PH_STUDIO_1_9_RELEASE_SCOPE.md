# PH Studio 1.9 — escopo para revisão

## Exportação em fluxo incluída na candidata

| Entrada e saída | Cobertura |
| --- | --- |
| JPEG baseline SDR para JPEG, PNG e TIFF | Leitura regional, codificação por linhas e intermediário RGB em disco para geometria compatível |
| DNG para JPEG, PNG e TIFF SDR | Tiras independentes sem compressão, Deflate ou JPEG sem perdas SOF3, com limites por tira e redução de ruído RAW |
| HDR mesclado e salvo no aplicativo para PNG SDR | Saída sRGB de 8 bits em faixas para projetos HDR → SDR compatíveis, em resolução original |
| HDR mesclado e salvo no aplicativo para Ultra HDR JPEG | Saída sRGB em resolução original, a partir de 12 MP, com mapa de ganho ISO 21496-1, ajustes criativos, geometria, vinheta, distorção, aberração cromática lateral, máscaras, restauração e efeitos quando o halo cabe no orçamento |

## Casos que usam o processamento anterior

JPEG progressivo e entradas com metadados que excluem a decodificação regional. DNG em blocos TIFF, orientação não normal, recortes do sensor, opcodes, balanço de branco automático ou tiras acima do limite. Ultra HDR por faixas com origem diferente de um ativo HDR mesclado, Display P3, redimensionamento, marca d'água, contraste local, remoção de franjas ou sobreposição acima do limite.

## Validação e distribuição

- No Galaxy S25 Ultra, o teste do exportador confirmou que JPEG e Ultra HDR aparecem no MediaStore, saem do estado pendente e podem ser decodificados com as dimensões esperadas. O Android reconheceu o mapa de ganho do Ultra HDR.
- No Galaxy desbloqueado, o teste da tela de exportação confirmou o botão Fechar e acionou Salvar na Galeria para JPEG e Ultra HDR. Na Biblioteca, PH e STUDIO aparecem na mesma linha.
- Os benchmarks completos com fotografias de 12, 50, 108 e 200 MP e a validação com DNGs de câmeras reais seguem pendentes.
- A numeração permanece em 1.7 (8) até a decisão de lançamento. Se a distribuição reservar o código 9 para a 1.8, o código 10 é a proposta para 1.9, sujeito ao histórico de códigos publicados.
- Os pacotes release dependem da chave de upload já configurada no projeto. Configure KEYSTORE_PATH, STORE_PASSWORD e KEY_PASSWORD no ambiente de build e execute assembleRelease e bundleRelease após a aprovação da versão.
