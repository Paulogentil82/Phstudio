# PH Studio 1.9 — revisão de estabilidade

## Correções verificadas

- A exportação não pode apontar para o original do projeto, incluindo caminhos canônicos equivalentes.
- A importação rejeita imagens indecodificáveis antes de persistir o projeto. Cópias privadas incompletas são descartadas e a publicação ocorre somente após a cópia terminar.
- A exportação SDR em faixas inclui o halo necessário para máscaras guiadas e nitidez local, reduzindo risco de artefatos nas bordas.

As três regressões foram reproduzidas antes da correção e passaram após a implementação. A compilação debug e a suíte JVM passaram com 116 testes, sem falhas, erros ou exclusões.

## Galaxy S25 Ultra

Dez testes instrumentados passaram na suíte normal, incluindo leitura de metadados ISO pelo Android/Skia, Ultra HDR em faixas, JPEG regional, PNG/TIFF orientados, salvamento pela interface na Galeria, MediaStore, importação e abertura de Ultra HDR de 9 MP e DNG Bayer JPEG sem perdas. O benchmark explícito, ignorado pela suíte normal por exigir arquivos de entrada, passou em execução separada.

| Dimensões | Importação | Exportação JPEG | Pico heap JVM amostrado | Pico PSS amostrado |
|---|---:|---:|---:|---:|
| 4000 x 3000 | 116 ms | 199 ms | 19,3 MiB | 173,3 MiB |
| 8160 x 6120 | 109 ms | 8,729 s | 79,6 MiB | 235,1 MiB |
| 12000 x 9000 | 221 ms | 22,184 s | 67,0 MiB | 234,4 MiB |
| 16320 x 12240 | 338 ms | 51,805 s | 67,1 MiB | 232,5 MiB |

Fotografia real, recortes de Samsung Galaxy S24 02.jpg, crédito Ganesh Mohan T, Wikimedia Commons: https://commons.wikimedia.org/wiki/File:Samsung_Galaxy_S24_02.jpg. JPEG qualidade 92, resolução original, sem ajustes e sem EXIF. Dimensões verificadas pelo decodificador Android. Memória e espaço livre amostrados a cada 500 ms, portanto picos transitórios podem não aparecer. Teste pela API do exportador; a Galeria foi testada separadamente pela interface. Sem comparação temporal prévia, não se quantifica ganho de tempo.

## Limitações

A validação física utilizou uma variante debug com sufixo .devvalidation para preservar a instalação original. Os artefatos debug normais mantêm a identidade do aplicativo. A chave de assinatura de produção não está disponível. O teste de DNG usa fixture sintética; não valida todos os arquivos reais Expert RAW, formatos proprietários LibRaw, nem todos os cenários de abertura de imagens e combinações de edição. O benchmark cobre JPEG SDR e não representa todas as combinações de formato e ajustes. A leitura RAW integral do editor ainda pode consumir memória significativa. A branch principal não foi modificada.
