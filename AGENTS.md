# PH Studio — orientações de desenvolvimento

## Contexto

- Aplicativo Android nativo em Kotlin, Jetpack Compose, Room e codecs nativos. Identificador oficial: com.aistudio.phstudio.kxrvmq.
- A linha de desenvolvimento atual é dev/1.9, versão 1.9 (código 10). Preserve os projetos e a compatibilidade da base de dados.
- Os documentos docs/PH_STUDIO_1_9_DEVELOPMENT.md, docs/PH_STUDIO_1_9_RELEASE_SCOPE.md e docs/PH_STUDIO_1_9_STABILITY.md registram a arquitetura, o escopo e as validações já realizadas.
- Preserve a interface em português do Brasil, o processamento offline e a configuração de assinatura existente.

## Fluxo de trabalho Superpowers

Quando o plugin Superpowers estiver disponível, aplique as habilidades pertinentes à tarefa. As instruções do usuário e as permissões do ambiente orientam a execução.

| Tipo de tarefa | Habilidades de referência |
| --- | --- |
| Recurso novo ou mudança de arquitetura | brainstorming, writing-plans, executing-plans |
| Falhas, travamentos ou regressões | systematic-debugging, test-driven-development |
| Revisão e integração | requesting-code-review, receiving-code-review, finishing-a-development-branch |
| Validação e entrega | verification-before-completion |

Comece pelo estado real do repositório e pela evidência disponível. Para falhas no celular, identifique a exceção no Logcat, reproduza o cenário e valide uma correção direcionada. Use testes de regressão para preservar o comportamento existente. Examine o diff e os resultados dos testes antes de concluir.

## Validação Android

- Gradle Wrapper 9.3.1, Android SDK 36.1, NDK 28.2.13676358 e CMake 3.22.1.
- Para mudanças de código, execute os testes relevantes e, quando aplicável, testDebugUnitTest, assembleDebug e bundleDebug.
- Para exportação, importação, memória e interface, priorize também testes instrumentados no Galaxy S25 Ultra ou dispositivo Android disponível. Use uma variante de validação com identificador separado para coexistir com a instalação oficial.
- Em Windows, um caminho temporário curto para os processos JVM de teste resolve o problema conhecido do SQLite em caminhos longos.
- Registre os resultados reais, falhas, testes pulados e limites dos formatos. Para desempenho em fotografias grandes, diferencie a codificação isolada da exportação completa no dispositivo.
- Preserve a branch main durante o desenvolvimento. A distribuição oficial depende dos critérios de aceite e da chave de assinatura existente. Mantenha as credenciais fora do Git.

As habilidades Superpowers organizam o trabalho de desenvolvimento. O aplicativo permanece independente do plugin.
