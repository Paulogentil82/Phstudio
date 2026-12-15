# PH Studio 1.9

A branch parte de b74b4d6, candidata ao encerramento do ciclo 1.8. A linha 1.8 segue em dev/1.8-streaming, com os resultados registrados em PH_STUDIO_1_8_VALIDATION.md. A versao de distribuicao conserva 1.7 (8) enquanto os criterios de aceite da 1.8 estiverem pendentes.

## Primeira entrega

- Implementar leitura e gravacao em disco para as etapas HDR que ainda materializam os planos completos. Preservar as estatisticas globais antes do mapeamento tonal.
- Comparar os resultados da rota em disco com a rota integral para os mesmos ajustes, incluindo picos luminosos, transicoes entre faixas e cancelamento.
- Ampliar o suporte RAW em fluxo para DNG com JPEG sem perdas em tiras com limites de tamanho validados antes da alocacao.
- Medir tempo, pico de memoria e espaco temporario em exportacoes no Android. Usar as mesmas quatro resolucoes para comparar com a linha 1.8.

A validacao de salvamento na Galeria e as medicoes fisicas de 12, 50, 108 e 200 MP ficaram adiadas. A promocao de uma versao de distribuicao exige esses resultados e um build com a chave de upload do projeto.
