# Dezoomify para Android (adaptação não oficial)

> **Este projeto não é o Dezoomify e não foi criado por mim.**
> O Dezoomify é um projeto de terceiros, com seus próprios autores e colaboradores.
> Este repositório é apenas uma adaptação pessoal para Android, feita por
> comodidade, para eu poder usar no celular o que o projeto original já faz muito bem.
> Todo o mérito do motor que baixa e monta as imagens é do projeto original.

- Site oficial do Dezoomify: <https://dezoomify.ophir.dev/>
- Repositório original: <https://github.com/dezoomify/dezoomify>

Se você quer a ferramenta de verdade, com suporte, documentação completa e todas as
plataformas (navegador, extensão, desktop e linha de comando), use o projeto original.
Este aplicativo não é afiliado a ele nem tem aprovação dos autores.

## O que é

O Dezoomify encontra os blocos (tiles) que um visualizador com zoom carrega no navegador
e os junta numa única imagem em alta resolução. Este repositório empacota esse mesmo
motor num aplicativo Android com um fluxo bem simples:

1. Copie o link da página da imagem.
2. Abra o aplicativo.
3. Ele detecta o link na área de transferência, baixa a imagem, comprime e salva na pasta que você escolheu.

## O que foi adicionado

O motor de download e montagem é o código original do Dezoomify (escrito em Rust),
compilado para Android sem reescrita. O que existe neste repositório é:

- **Aplicativo em Kotlin** (pasta `android/`), com interface, leitura da área de
  transferência, serviço em segundo plano e acesso à pasta de destino.
- **Um pequeno patch** no motor original (pasta `patches/`), com duas mudanças:
  - inclui o OpenSSL no binário quando compilado para Android, que não tem um OpenSSL de sistema;
  - adiciona a variável de ambiente `DEZOOMIFY_MAX_RAM_MB`, que limita a memória usada para montar a imagem.
- **Um script de build** (`scripts/build.sh`) que baixa o projeto original numa versão
  fixa, aplica o patch, compila o motor para Android e gera o APK.

O código do projeto original não é copiado para este repositório. Ele é baixado de
<https://github.com/dezoomify/dezoomify> na hora de compilar.

## Funcionalidades

- Detecta automaticamente um link copiado ao abrir o aplicativo (pode ser desligado).
- Aceita também o botão Compartilhar do navegador.
- Salva numa pasta escolhida por você, dentro de uma subpasta chamada `Dezoomify`.
- Baixa em segundo plano, com notificação de progresso e botão para cancelar.
- Retoma downloads interrompidos, reaproveitando os blocos já baixados.
- Botão para limpar a pasta de destino (apaga apenas a subpasta `Dezoomify` e o cache
  temporário do aplicativo, sempre com confirmação).
- Escolha de qualidade e de resolução máxima.

## Compressão e qualidade

O padrão é JPEG com qualidade 95, que na prática não mostra diferença visível do
original e gera arquivos bem menores que PNG.

| Opção | Formato | Observação |
|---|---|---|
| Alta (padrão) | JPEG 95 | Visualmente idêntico ao original, arquivo bem menor que PNG |
| Econômica | JPEG 88 | Arquivos ainda menores |
| Sem perdas | PNG | Pixels exatos, arquivos muito maiores |

Num teste com a mesma imagem, o JPEG 95 ficou com 20 MB e o PNG com 62 MB.
JPEG é um formato com perda, então apenas o PNG é matematicamente sem perdas.

## Uso de memória

Imagens muito grandes podem ter centenas de milhões ou bilhões de pixels. O motor
monta a imagem usando cerca de 4 bytes por pixel, e por padrão mantém isso na RAM
quando há memória sobrando, o que é inviável num celular.

O aplicativo limita a memória usada na montagem a 512 MB. Imagens maiores usam o
armazenamento do celular como área de trabalho temporária. O custo é espaço livre em
disco e mais tempo, não qualidade.

Medições feitas num computador Linux (motor compilado para desktop, com o mesmo limite):

| Imagem | Pico de RAM | Tempo | Arquivo |
|---|---|---|---|
| 1,5 gigapixel, PNG, sem limite | 6,4 GB | não medido | não medido |
| 1,5 gigapixel, JPEG 95, com limite | 0,08 GB | 485 s | 664 MB (JPEG 95) |
| tamanho médio (nível limitado a 22.000 px) | 0,40 GB | 71 s | 70 MB (JPEG 95) |

Essas medições foram feitas no computador, não no celular. O consumo real no aparelho
pode variar.

## Instalação

O APK é assinado com uma chave de debug, adequado para instalação manual no próprio
aparelho. Não é um aplicativo da Play Store.

1. Baixe o `Dezoomify.apk` (na seção Releases deste repositório, se disponível, ou compile você mesmo).
2. Abra o arquivo no celular e permita a instalação de apps desconhecidos para o aplicativo que você usou para abri-lo.
3. Se o Play Protect avisar, escolha instalar mesmo assim.
4. Abra o aplicativo, aceite a permissão de notificações e escolha a pasta de destino.

Requisitos: Android 8.0 ou mais novo, processador arm64 (praticamente todo celular atual).

No Android 11 ou mais novo, o seletor de pastas não permite escolher a raiz de
"Download". Escolha `Documentos`, `Imagens` ou outra pasta.

## Como compilar

Pré-requisitos (Linux x86_64):

- JDK 17
- Android SDK com plataforma 34 e NDK 27 (`ANDROID_HOME` e `JAVA_HOME` definidos)
- Rust, instalado com `rustup` (a versão exata é escolhida pelo projeto original)
- Node.js e `pnpm` (o projeto original usa Node para gerar parte do motor)
- `git`, `perl`, `make` e `gcc` (necessários para compilar o OpenSSL)

```bash
git clone <url-deste-repositorio>
cd dezoomify-android
scripts/build.sh
```

O APK sai em `dist/Dezoomify.apk`. A primeira compilação baixa e compila muita coisa e
pode levar vários minutos.

## Como funciona por dentro

- O Android só permite executar binários que acompanham o aplicativo, então o motor
  (a linha de comando do Dezoomify, compilada para arm64) vai dentro do APK como
  `libdezoomify.so`.
- O aplicativo executa esse binário com `--json` e lê os eventos de progresso da saída.
- O download e a compressão acontecem numa pasta privada do aplicativo. Ao terminar,
  o arquivo é copiado para a pasta que você escolheu, usando o seletor de pastas do
  sistema, sem pedir acesso amplo ao armazenamento.
- Um serviço em primeiro plano mantém o download rodando com o aplicativo fechado.

## Limitações

- Sem garantias. Foi testado apenas pelo autor, em um aparelho.
- Funciona onde o motor original funciona. Sites que protegem os blocos das imagens
  ou exigem login podem falhar.
- Somente arm64.
- Imagens gigantes são lentas e precisam de bastante espaço livre no armazenamento.

## Uso responsável

Muitas imagens com zoom (museus, bibliotecas, arquivos) têm direitos autorais ou termos
de uso próprios. Use esta ferramenta de acordo com a lei e com as regras de cada site.

## Licença e créditos

O Dezoomify é distribuído sob a **GNU General Public License v3.0 ou posterior**.
Este repositório contém trabalho derivado dele e usa a mesma licença (arquivo `LICENSE`).

- **Dezoomify**, por seus autores e colaboradores: <https://github.com/dezoomify/dezoomify>
  (site: <https://dezoomify.ophir.dev/>). Todo o motor de descoberta, download e
  montagem de imagens vem desse projeto.
- O arquivo `android/app/src/main/assets/cacert.pem` é o pacote de certificados raiz
  da Mozilla, distribuído em <https://curl.se/docs/caextract.html> (licença MPL 2.0).
- O aplicativo em Kotlin e o script de build são a adaptação feita neste repositório.
