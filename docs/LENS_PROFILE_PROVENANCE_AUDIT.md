# Auditoria de Proveniência dos Perfis Ópticos Integrados — PH Studio 1.7

## 1. Objetivo da Auditoria

Durante a revisão técnica da transição da versão 1.6 para a 1.7, auditou-se o arquivo integrado:

- `app/src/main/assets/lens_profiles/ph_lensfun_verified.xml`
- `app/src/main/java/com/example/optics/LensProfileRepository.kt`

## 2. Achado Técnico

Na versão 1.6, os 13 perfis ópticos integrados de lentes intercambiáveis foram atribuídos como `"Lensfun Open-Source Database (verificado)"`. Entretanto, o repositório offline não inclui hash de commit upstream do projeto `lensfun/lensfun` nem arquivos XML originais verificados diretamente contra a base oficial Lensfun.

## 3. Ação Corretiva Aplicada em PH Studio 1.7

Para garantir integridade técnica e transparência total sem quebrar compatibilidade com projetos da versão 1.6 nem testes de regressão:

1. **Rótulo e metadados corrigidos:** Todos os perfis integrados agora são marcados explicitamente com `isApproximateCalibration = true` e atribuição transparente:
   `"Perfil Óptico de Referência PH Studio (esquema Lensfun XML v2; aproximado — não verificado contra commit upstream)"`.
2. **Nenhuma fabricação para smartphones:** Modelos de câmeras de smartphone (Samsung Galaxy S25 Ultra, S25, S24 Ultra, Pixel 9 Pro) continuam intencionalmente **sem** coeficientes de distorção fabricados, preservando a detecção de dupla correção óptica e o modo manual.
3. **Importação verificada pelo usuário:** Usuários podem importar arquivos XML oficiais do projeto Lensfun (`https://github.com/lensfun/lensfun`, licença CC-BY-SA-3.0) diretamente pelo fluxo **Importar XML Lensfun** no aplicativo, validados por `LensProfileParser`.
4. **Compatibilidade de IDs preservada:** Os identificadores internos (`lf_canon_ef_24_70_f28_l_ii`, `lf_canon_rf_24_105_f4_l_is_usm`, etc.) permanecem estáveis para que projetos salvos na v1.6 abram sem quebra de dependência de perfil.

## 4. Tabela de Proveniência dos Perfis Integrados

| ID do Perfil | Montagem / Lente | Modelos Matemáticos | Status de Proveniência |
|---|---|---|---|
| `lf_canon_ef_24_70_f28_l_ii` | Canon EF 24-70mm f/2.8L II USM | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_canon_ef_50_f18_stm` | Canon EF 50mm f/1.8 STM | ptlens, linear TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_canon_rf_24_105_f4_l_is_usm` | Canon RF 24-105mm f/4L IS USM | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_nikon_af_s_24_70_f28g` | Nikon AF-S 24-70mm f/2.8G ED | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_nikon_z_24_70_f4_s` | Nikon NIKKOR Z 24-70mm f/4 S | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_nikon_z_50_f18_s` | Nikon NIKKOR Z 50mm f/1.8 S | ptlens, linear TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_sony_fe_24_70_f28_gm_ii` | Sony FE 24-70mm F2.8 GM II | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_sony_fe_35_f14_gm` | Sony FE 35mm F1.4 GM | ptlens, linear TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_sony_fe_85_f18` | Sony FE 85mm F1.8 | ptlens, linear TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_fuji_xf_18_55_f28_4_r_lm_ois` | Fujifilm XF 18-55mm F2.8-4 R LM OIS | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_fuji_xf_35_f14_r` | Fujifilm XF 35mm F1.4 R | ptlens, linear TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_sigma_24_70_f28_dg_dn_art` | Sigma 24-70mm F2.8 DG DN Art | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
| `lf_tamron_28_75_f28_di_iii_vxd_g2` | Tamron 28-75mm F/2.8 Di III VXD G2 | ptlens, poly3 TCA, pa vignette | Referência aproximada PH Studio (esquema Lensfun XML v2) |
