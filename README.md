# 🎙️ GodSpeak Android

> Ditado por voz para Android: um botão flutuante com microfone que digita o que você fala em qualquer campo de texto, de qualquer app.

| | |
|---|---|
| **Plataforma** | Android 9 ou mais novo (64 bits) |
| **Tecnologias** | Kotlin · Jetpack Compose · sherpa-onnx (Parakeet/Whisper) · serviço de acessibilidade |
| **Versão** | 0.1 |
| **Base** | Versão modificada do TalkType |
| **Status** | Projeto pessoal, em uso |

---

## 📖 Sobre

O **GodSpeak** é uma alternativa pessoal ao Wispr Flow e ao VoiceInk, feita para o Samsung Galaxy S24 Ultra. É uma versão modificada do **TalkType**: um botão flutuante com microfone que digita o que você diz no campo de texto em que estiver.

## ✨ Funcionalidades

- **Botão flutuante** sobre qualquer app, enquanto o teclado está aberto. Toque para falar e toque de novo para inserir o texto. Arraste para mover. Segure para trocar de motor (ponto azul = nuvem) e, durante a gravação, segure para descartar.
- **Motor no aparelho:** modelos Parakeet ou Whisper via [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx), baixados dentro do app. O áudio nunca sai do celular.
- **Motor na nuvem:** qualquer API compatível com a da OpenAI. O padrão é o Groq (`whisper-large-v3-turbo`).
- **Limpeza com IA (opcional):** um modelo de linguagem remove vícios de fala e corrige a pontuação. O padrão é o `openai/gpt-oss-120b`, no Groq.
- **Números em algarismos:** "vinte e cinco" vira 25, com tratamento para anos, horas, telefones e decimais (`Numbers.kt`, coberto por testes unitários).
- **Dicionário:** regras de correção "ouvido → pretendido" aplicadas em todos os motores, mais uma lista de palavras incomuns usada pelo motor da nuvem e pela limpeza com IA.
- **Histórico** dos ditados recentes, guardado no celular.
- **Importação do VoiceInk:** `tools/import_voiceink.py` copia as substituições e o vocabulário do VoiceInk, do Mac para o celular, por USB, adicionando só o que for novo.

A chave da API é digitada no app e fica guardada apenas no armazenamento privado do app, no celular.

## 🛠️ Tecnologias

- **Linguagem:** Kotlin, com interface em Jetpack Compose.
- **Reconhecimento de voz local:** sherpa-onnx. O arquivo `app/libs/sherpa-onnx-1.13.8.aar` é a biblioteca pré-compilada das releases do GitHub do sherpa-onnx.
- **Android:** serviço de acessibilidade (sobreposição do botão e inserção de texto), `minSdk 28`, `targetSdk 35`.
- **Ferramentas:** script em Python para importar o dicionário do VoiceInk.

## 📁 Estrutura do projeto

| Arquivo | O que faz |
|---|---|
| `DictationService.kt` | Serviço de acessibilidade: sobreposição do botão, fluxo de gravação e inserção do texto |
| `BubbleView.kt` | Desenha os estados do botão |
| `Audio.kt` | Captura do microfone, codificação WAV e divisão de áudios longos |
| `Transcribe.kt` | Reconhecedor local, cliente da nuvem, limpeza e regras de correção |
| `ModelStore.kt` | Catálogo de modelos e downloads com retomada |
| `MainActivity.kt` | Tela de configurações (Compose) |
| `Prefs.kt`, `History.kt` | Armazenamento das configurações e do histórico de ditados |
| `tools/import_voiceink.py` | Importa o dicionário do VoiceInk para o celular |

## 📥 Instalação (sem compilar)

Baixe o `GodSpeak.apk` no celular e abra-o (o Android pede para permitir instalações vindas do navegador). Precisa de um celular Android de 64 bits com Android 9 ou mais novo.

Como o app não foi instalado por uma loja, o Android bloqueia o botão de acessibilidade no início: abra **Configurações → Apps → GodSpeak**, toque no menu de três pontos e escolha **"Permitir configurações restritas"**.

> O APK de release é assinado com a **chave de debug** do Android Studio. Para instalar por cima uma versão que você mesmo compilou, desinstale antes a versão de release (e vice-versa).

## 🚀 Como executar em desenvolvimento

Precisa do **JDK 17** e do **Android SDK** (plataforma 35). Aponte o `JAVA_HOME` para o JDK e crie o arquivo `local.properties` com `sdk.dir=<caminho do Android SDK>`.

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## ⚙️ Configuração (primeiro uso)

No app: permita o microfone, ative **"Botão flutuante do GodSpeak"** em **Configurações → Acessibilidade → Apps instalados** e baixe um modelo (ou informe uma chave de API e escolha Nuvem). Reinstalar pode desligar a chave de acessibilidade; ligue de novo se o botão sumir.

Em celulares **Samsung**, toque também em **Permitir** ao lado de "Manter ativo em segundo plano". Sem isso, o sistema congela o app poucos segundos depois que o botão some, e o botão deixa de aparecer.

## 📌 Observações

- Este repositório é uma versão **modificada** do TalkType: o nome do pacote interno continua `app.talktype`.
- Backup importante: a chave de debug do Android Studio (`~/.android/debug.keystore`) assina o APK. Sem ela, o Android recusa atualizar o app por cima de uma versão instalada.

## 📜 Licença e créditos

Projeto derivado do **TalkType**, com reconhecimento de voz por [sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx). Consulte as licenças dos projetos originais para as condições de uso.

## 👤 Autor

**Heitor Boracine** — [@HeitorBoracine](https://github.com/HeitorBoracine)
