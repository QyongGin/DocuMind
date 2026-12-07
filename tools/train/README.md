# 학습 도구 (tools/train)

답변 모델(A.X 4.0 Light, Gemma 4 12B)을 학습 서버(AWS g5.xlarge, A10G 24GB)에서 QLoRA로 학습하고, 데스크탑 Ollama에 올려 개발셋으로 전후를 비교하기까지 쓰는 스크립트다. 결정은 ADR-0033(학습은 반드시, 쓸지는 비교로)·ADR-0035(채택 규칙)·ADR-0010(AWS에 올리는 범위), 계획과 설정 근거는 `docs/rag/m2/1회차-학습-계획-20261103.md`.

| 파일 | 하는 일 |
|---|---|
| `model_recipe.py` | 모델마다 다른 학습 설정(끝 토큰, LoRA 대상 층, 학습 틀, 합치는 방법)을 `deploy/models/<모델>/recipe.env`에서 읽는다(0절) |
| `data.py` | 학습 예시를 대화형 프롬프트·답 형식으로 바꾸고, 종류 비율대로 검증 몫을 고른다(같은 문서 묶음은 갈라지지 않게) |
| `official_tokenizer.py` | 토크나이저를 원본의 공식 `tokenizer.json` 규칙 그대로 부르고(`TokenizersBackend`), 채팅 틀과 숫자가 든 글을 자르는 규칙, 저장할 파일이 공식 파일과 같은지 확인한다(이슈 #280) |
| `check_lengths.py` | 학습 파일의 길이를 그 모델의 토크나이저와 학습 틀로 세어, 학습 최대 길이와 서빙 문맥을 넘는 예시를 알려 준다(가중치 없이 맥북에서도 된다) |
| `reshard_weights.py` | 파일 하나짜리 원본 가중치를 4GB 조각으로 나눈다(RAM보다 큰 파일은 학습 서버에서 열리지 않는다) |
| `sliding_attention.py` | 창 주의를 창에 드는 칸만 계산한다(묶음 1, 패딩 없음, 캐시 없음일 때만. 다르면 멈춘다) |
| `train_qlora.py` | 4비트 원본 + LoRA 어댑터로 답 부분만 학습한다. 위 확인과 예시가 최대 길이 안인지를 먼저 본다. 학습한 어댑터에서 이어 학습도 한다(8절) |
| `train_dpo.py` | 4회차: 3회차 어댑터를 이어 선호 쌍으로 학습한다(DPO + 선호 답 가능도). 같은 확인을 먼저 한다(7절) |
| `merge_adapter.py` | 어댑터를 bf16 원본에 합쳐 Hugging Face 폴더로 저장한다(GPU에서, 또는 텐서 하나씩) |
| `../../deploy/models/convert.sh` | 합친 폴더를 운영 모델과 같은 도구(llama.cpp b11312)로 4비트 GGUF로 바꾼다(`SOURCE_DIR`) |
| `../../deploy/models/import.sh` | 데스크탑 Ollama에 등록하고 채팅 틀을 확인한다 |

## 0. 모델 고르기

`train_qlora.py`, `train_dpo.py`, `merge_adapter.py`, `check_lengths.py`에 `--recipe deploy/models/<모델>`을 준다. 주지 않으면 A.X 4.0 Light다. 코드는 모델 이름으로 갈라지지 않고 `recipe.env`의 값만 본다.

| 값 | A.X 4.0 Light | Gemma 4 12B | 하는 일 |
|---|---|---|---|
| `TRAIN_EOS_TOKEN` | `<\|im_end\|>` | `<turn\|>` | 답의 끝 토큰. 서빙의 stop과 같다 |
| `TRAIN_LORA_TARGETS` | `all-linear` | 글 층 정규식 | 어댑터를 붙일 층. 글이면 이름 전체가 맞는 층만 |
| `TRAIN_LORA_MODULES` | 없음 | 328 | 붙은 층 수가 다르면 학습하지 않는다 |
| `TRAIN_MERGE` | `gpu` | `stream` | 합치는 방법. 원본이 GPU와 RAM보다 크면 `stream` |
| `TRAIN_ATTENTION` | 없음(모델 그대로) | `block_sliding` | 학습 때 주의 계산. `block_sliding`은 창 주의 층을 창에 드는 칸만 계산한다(값은 같고 긴 글에서 빠름). `--attention model`로 끈다 |
| `TRAIN_MODEL_TYPE`, `TRAIN_VOCAB_SIZE` | 없음 | `gemma4_unified`, 262144 | 모델 폴더가 설정의 모델인지 |
| `TRAIN_CHAT_TEMPLATE`, `TRAIN_OFFICIAL_TEMPLATE_SHA256` | 없음 | 학습 틀, 공식 틀 해시 | 공식 틀이 답이 있을 때 입력을 바꾸는 모델만. 공식 파일을 해시로 고정하고 학습 틀이 서빙 입력과 토큰까지 같은지 본 뒤 쓴다 |

Gemma 4 12B의 공식 틀은 사고를 끄면 답 자리에 빈 사고 칸(`<|channel>thought`, `<channel|>`)을 넣지만 답이 있는 글에서는 뺀다. TRL은 두 글이 갈라지는 곳부터 답으로 보므로 공식 틀로 학습하면 빈 칸 없이 학습하고 빈 칸을 넣어 서빙하게 된다. `deploy/models/gemma4-12b/train_chat_template.jinja`는 빈 칸을 프롬프트에 두고 답과 끝 토큰만 잇는다.

## 1. 학습 서버 준비(한 번)

학교 와이파이는 바깥 22번 포트를 막고, 학교 계정은 보안 그룹을 바꾸지 못한다. 그래서 서버를 Tailscale로 맥북과 같은 tailnet에 붙여 그 주소로 접속한다. 처음 한 번은 다른 경로로 서버에 들어가 Tailscale을 깔고 붙인다. 그 뒤로는 서버를 켜면 저절로 붙는다.

```bash
curl -fsSL https://tailscale.com/install.sh | sh
sudo tailscale up --hostname aws-train
```

맥북 `~/.ssh/config`에 `Host aws-train`(서버의 Tailscale 주소, `User ubuntu`, 키 파일)을 두고 `ssh aws-train`으로 접속한다. 아래는 학습 서버에서 실행한다.

Deep Learning AMI(PyTorch 2.13, Ubuntu 26.04)는 PyTorch를 `/opt/pytorch` 가상환경(Python 3.13)에 둔다. 시스템 Python(3.14)에는 없다. 이 환경에 학습 라이브러리를 고정 목록 그대로 `--no-deps`로 더한다. 의존성을 pip에 맡기면 PyTorch가 요구하는 cuBLAS 13.1이 AMI의 cuBLAS 13.8 자리(pip 기록 없이 깔린 파일)를 덮어써, peft가 불러오는 TransformerEngine이 깨진다.

```bash
git clone https://github.com/QyongGin/DocuMind.git ~/DocuMind
cd ~/DocuMind && git checkout develop
source /opt/pytorch/bin/activate
pip install --no-deps -r tools/train/requirements.txt
python -c "import torch, peft, trl; print(torch.cuda.get_device_name(0))"
python -c "from huggingface_hub import snapshot_download; snapshot_download('skt/A.X-4.0-Light', revision='ba21c20ea1b31ded1ec3e2fb432335077dc4be98', local_dir='$HOME/models/ax40light')"
```

원본 커밋은 운영 모델(`deploy/models/ax40light/recipe.env`)과 같다. 다른 커밋으로 학습하면 전후 비교에 원본 차이가 섞인다. 원본(14GB) 내려받기는 약 7분 걸렸다(2026-11-03).

## 2. 학습 데이터 올리기(맥북)

AWS에는 학습 몫만 올린다(ADR-0010). 1회차 파일은 반출 범위 검사를 통과했다(`docs/rag/m2/1회차-준비-작업계획-20261101.md` §6).

```bash
ssh aws-train "mkdir -p ~/data"
scp Assets/train/round1/round-ga.jsonl aws-train:~/data/
```

## 3. 한 바퀴 시험(학습 서버)

20개로 10걸음만 학습해 합치기와 변환까지 막히는 곳이 없는지 본다.

```bash
cd ~/DocuMind/tools/train
python train_qlora.py --model ~/models/ax40light --data ~/data/round-ga.jsonl --out ~/runs/smoke --limit 20 --max-steps 10
python merge_adapter.py --model ~/models/ax40light --adapter ~/runs/smoke/adapter --out ~/merged/smoke
cd ~/DocuMind
MODEL_VOLUME=$HOME/model_work_smoke SOURCE_DIR=$HOME/merged/smoke deploy/models/convert.sh deploy/models/ax40light-r1
```

데스크탑에는 `OLLAMA_NAME=ax40light-smoke:q4km`으로 등록해(5절) 답 하나를 확인한다.

## 4. 본 학습(학습 서버)

180개를 3번 반복까지 학습하고, 검증 20개의 손실이 가장 낮은 반복의 체크포인트를 남긴다. 결과 폴더의 `run_manifest.json`에 설정, 데이터 SHA256, 라이브러리 판, 시간, 최대 GPU 메모리가 남는다.

```bash
cd ~/DocuMind/tools/train
python train_qlora.py --model ~/models/ax40light --data ~/data/round-ga.jsonl --out ~/runs/r1
python merge_adapter.py --model ~/models/ax40light --adapter ~/runs/r1/adapter --out ~/merged/ax40light-r1
cd ~/DocuMind
MODEL_VOLUME=$HOME/model_work SOURCE_DIR=$HOME/merged/ax40light-r1 deploy/models/convert.sh deploy/models/ax40light-r1
```

## 5. 데스크탑으로 옮겨 등록

맥북에서 받아 데스크탑으로 넘긴다(약 4.4GB).

```bash
scp aws-train:~/model_work/ax40light-r1/ax40light-r1-Q4_K_M.gguf ~/Downloads/
scp ~/Downloads/ax40light-r1-Q4_K_M.gguf desktop:~/
```

데스크탑 WSL, 저장소 루트에서 Ollama 볼륨에 넣고 등록한다(compose의 ollama가 떠 있어야 한다).

```bash
docker run --rm -v model_work:/work -v "$HOME":/in --entrypoint sh ollama/ollama:latest -c "mkdir -p /work/ax40light-r1 && cp /in/ax40light-r1-Q4_K_M.gguf /work/ax40light-r1/"
deploy/models/import.sh deploy/models/ax40light-r1
```

"채팅 틀 확인: 입력 토큰 6개, 공식 틀과 같다"가 나와야 한다.

## 6. 개발셋 전후 비교

데스크탑 WSL에서 AI 서버의 생성 모델만 바꿔 올린다. 프롬프트의 날짜 줄(오늘, 문서 게시일)을 반드시 켠다. 학습 예시의 입력과 학습 전 기준선이 모두 날짜 줄을 켠 모양이고, 설정 기본값은 꺼짐이다. 끄고 재면 입력 모양이 달라져 비교가 무효다(2026-11-03에 한 번 끄고 재서 다시 쟀다).

```bash
OLLAMA_LLM_MODEL=ax40light-r1:q4km AI_PROMPT_DATE_LINES_ENABLED=true DOCKER_CONFIG=~/.docker-nocreds docker compose --project-name documind_desktop -f docker-compose.yml -f docker-compose.gpu.yml -f docker-compose.eval.yml --env-file .env up -d mysql chromadb ollama ai-server
```

같은 프롬프트에 온도 0이어도 Ollama(llama.cpp)는 직전 질문의 계산 재사용과 GPU 연산 순서 때문에 답 글자가 실행마다 조금씩 달라진다(2026-11-03: 프롬프트가 같은 개발셋 10문항 중 7문항의 답 글자가 전날 실행과 달랐다). 그래서 학습 전 모델도 같은 날 같은 서버 상태로 다시 재서 짝 비교하고, 학습 전 모델끼리 비교한 차이를 측정 잡음으로 함께 적는다.

맥북 `tools/corpus`에서 학습 전 기준선과 같은 날짜로 묻는다(`docs/development/local-gpu/평가-실행-절차.md`).

```bash
.venv/bin/python -m corpus evalset run --ai-url http://localhost:18000 --out ../../Assets/eval/runs/<날짜>-m2-train-r1 --index repro-20261010-develop15e776c --version v3 --ids "$(cat ../../Assets/eval/work/m2/dev_ids.txt)" --as-of 2026-10-31
```

학습 전 기준선은 `Assets/eval/runs/20261102-m2-s6-refusal-sentence-asof1031`이다. 판정이 갈린 문항은 두 답을 나란히 놓고 같은 기준으로 다시 판정한다(`docs/rag/m2/거절문장-기준선-20261102.md` §4).

## 7. 4회차: 3회차 모델에 선호 학습(DPO)

학습 몫 새 질문에 3회차 모델이 낸 틀린 답을 비선호 답, 판정을 통과한 목표 답을 선호 답으로 짝지어 3회차 어댑터를 이어 학습한다. 설계 `docs/rag/m2/4회차-학습-설계-20261103.md`, 결정 ADR-0053.

### 7-1. 선호 쌍 만들기(맥북 `tools/corpus`)

데스크탑에 데이터셋 스택을 올리고 SSH 터널을 연다(`docs/development/local-gpu/데이터셋-색인-절차.md`). 데이터셋 스택은 서비스 스택과 모델 볼륨을 함께 써서 3회차 모델 `ax40light-r3:q4km`을 그대로 부른다.

1. 새 질문 묶음을 표 근거 40%, 답 없음 30%로 계획한다. 1~3회차에 쓴 문서 묶음은 빼고, 이어서 1~3회차와 같은 단계(질문 → 근거 → 목표 답 → 자동 검사 → Claude 판정)를 돈다.

   ```bash
   .venv/bin/python -m corpus trainset plan --batch r4-a --size 600 --kinds fact=10,procedure=9,table=40,multi=6,partial=5,refuse_guide=22,refuse_offtopic=8 --skip-batches r1-g,r1-h,r2-a,r2-b,r2-c,r3-a
   ```

2. 3회차 모델의 답을 문항마다 4번(온도 0.7) 받는다. 답은 `probes-ax40light-r3-q4km.jsonl`에 따로 쌓여 학습 전 A.X의 기록과 섞이지 않는다.

   ```bash
   .venv/bin/python -m corpus trainset probe --batch r4-a --model ax40light-r3:q4km
   ```

3. 규칙(거절 문장, 값 대조)으로 못 가른 답만 격리된 Claude가 판정한다. `claude -p`를 부르므로 사용자 터미널에서 돌린다.

   ```bash
   .venv/bin/python -m corpus trainset judge-probes --batch r4-a --probe-model ax40light-r3:q4km
   ```

4. 선호 쌍 파일을 쓴다. 판정 전인 답이 남았거나 지난 입력 규칙이 섞였으면 쓰지 않고 멈춘다. 지어내기 쌍이 과잉 거절 쌍보다 적으면 과잉 거절 쌍을 줄이고 그 수를 알려 준다(늘리려면 답 없는 질문 묶음을 더 만든다).

   ```bash
   .venv/bin/python -m corpus trainset pairs --batches r4-a --probe-model ax40light-r3:q4km --out-dir ../../Assets/train/round4
   ```

`manifest.json`의 쌍 종류(`types`)와 수를 보고, 1~3회차와 같은 반출 범위 검사(학습 몫, 개인정보, 평가 문서와 겹침 0)와 쌍 30개 원문 대조를 한 뒤 올린다.

### 7-2. 학습(학습 서버)

맥북에서 선호 쌍 파일과 3회차 어댑터 폴더를 올린다. 3회차 어댑터는 데스크탑 `~/incoming/adapters/`에 보관해 두었다.

```bash
scp Assets/train/round4/pairs.jsonl aws-train:~/data/
ssh aws-train "mkdir -p ~/runs/r3" && scp -r <3회차 adapter 폴더> aws-train:~/runs/r3/adapter
```

20쌍으로 10걸음 한 바퀴 시험을 한 뒤 본 학습을 한다. 프롬프트와 답이 8,192토큰을 넘는 쌍이 있으면 학습 전에 멈춘다. 기준 모델은 TRL이 시작 어댑터를 "ref"로 복사해 고정한 것이고, 결과 폴더의 `adapter`에는 학습한 어댑터만 남는다. `run_manifest.json`의 `best_eval`에 검증 몫의 `eval_rewards/accuracies`(선호 답의 보상이 비선호 답보다 큰 쌍의 비율)가 남는다.

```bash
cd ~/DocuMind/tools/train
python train_dpo.py --model ~/models/ax40light --adapter ~/runs/r3/adapter --data ~/data/pairs.jsonl --out ~/runs/r4-smoke --limit 20 --max-steps 10
python train_dpo.py --model ~/models/ax40light --adapter ~/runs/r3/adapter --data ~/data/pairs.jsonl --out ~/runs/r4
python merge_adapter.py --model ~/models/ax40light --adapter ~/runs/r4/adapter --out ~/merged/ax40light-r4
cd ~/DocuMind
MODEL_VOLUME=$HOME/model_work SOURCE_DIR=$HOME/merged/ax40light-r4 deploy/models/convert.sh deploy/models/ax40light-r4
```

데스크탑 등록(5절)과 전후 비교(6절)는 이름만 `ax40light-r4`로 바꿔 같은 절차로 한다. 새 평가 데이터 260문항도 같은 날 학습 전 모델과 짝 비교한다.

## 8. Gemma 4 12B

원본은 `google/gemma-4-12B-it`(Apache 2.0, 로그인 필요 없음)이고 파일 하나가 23.9GB다. RAM 16GB에서는 열리지 않아 먼저 조각으로 나눈다.

```bash
hf download google/gemma-4-12B-it --revision 43c9d014b231474fa7212dbb48a762566c2b255d --local-dir ~/models/gemma-4-12B-it
cd ~/DocuMind/tools/train
python reshard_weights.py --model ~/models/gemma-4-12B-it --out ~/models/gemma-4-12B-it-sharded
```

길이를 Gemma 토큰으로 다시 세고, 넘는 예시를 정리한 뒤 학습한다. 같은 글이 A.X보다 길다(2026-11-29 학습 파일 1,015개에서 최대 17,567토큰). A10G 24GB의 최대 길이는 15,500토큰, 1,200개 2회는 약 10.5시간(창 주의 덩이 계산을 끄면 약 17시간)으로 본다. 재어 본 값은 `docs/rag/m2/Gemma-4-12B-학습-경로-준비-20261201.md`에 있다.

```bash
export PYTORCH_CUDA_ALLOC_CONF=expandable_segments:True
python check_lengths.py --recipe ../../deploy/models/gemma4-12b --model ~/models/gemma-4-12B-it-sharded --data <학습 파일> --max-length 15500 --num-ctx 17408
python train_qlora.py --recipe ../../deploy/models/gemma4-12b --model ~/models/gemma-4-12B-it-sharded --data <학습 파일> --out ~/runs/<이름> --max-length 15500 --epochs 2 --learning-rate 1e-4 --valid-size 60
python merge_adapter.py --recipe ../../deploy/models/gemma4-12b --model ~/models/gemma-4-12B-it-sharded --adapter ~/runs/<이름>/adapter --out <합친 폴더>
```

학습 몫과 검증 몫을 문서 단위로 미리 나눠 두 파일로 만들었으면 `--valid-size` 대신 `--valid-data <검증 파일>`을 준다. `--data` 전체가 학습 몫이 되고, 검증 몫을 떼어 내지 않으므로 `meta.group_id`가 없어도 된다. `run_manifest.json`의 `valid_data_sha256`에 검증 파일 해시가 남는다.

이미 학습한 어댑터에서 이어 학습하려면 `--adapter`에 그 어댑터 폴더(결과의 `adapter`나 `checkpoints/checkpoint-<걸음>`)를 준다. 어댑터 가중치에서 시작하고 옵티마이저와 학습률 일정은 새로 시작한다. 어댑터의 `adapter_config.json`이 지금 인자(`--lora-r`, `--lora-alpha`, 모델 설정의 대상 층, `--model`)와 다르면 다른 칸을 모두 찍고 학습 전에 멈춘다. 결과 폴더에는 체크포인트를 쓰고 오래된 것을 지우므로 시작 어댑터가 `--out` 안에 있어도 멈춘다. 학습률, 반복 수, 준비 걸음 몫(`--warmup-ratio`, 기본 0.05)은 새 학습과 같이 따로 준다. `run_manifest.json`의 `continued`와 `start_adapter`(경로, 가중치 SHA256, 어댑터 설정)에 시작 어댑터가 남는다. 합치기와 변환은 새 학습의 어댑터와 같다.

```bash
python train_qlora.py --recipe ../../deploy/models/gemma4-12b --model ~/models/gemma-4-12B-it-sharded --adapter <시작 어댑터 폴더> --data <보완 학습 파일> --valid-data <검증 파일> --out ~/runs/<새 이름>-smoke --max-length 15500 --epochs 1 --learning-rate <학습률> --limit 20 --max-steps 4
python train_qlora.py --recipe ../../deploy/models/gemma4-12b --model ~/models/gemma-4-12B-it-sharded --adapter <시작 어댑터 폴더> --data <보완 학습 파일> --valid-data <검증 파일> --out ~/runs/<새 이름> --max-length 15500 --epochs <반복 수> --learning-rate <학습률>
```

변환과 등록은 A.X와 같다. 새 모델 폴더의 `recipe.env`에 `TEMPLATE_DIR=deploy/models/gemma4-12b`, `EXPECTED_PROMPT_TOKENS=14`, `OLLAMA_RUN_FLAGS=--think=false`를 둔다(라이선스 전문은 `TEMPLATE_DIR`의 `LICENSE`를 쓴다). 합친 폴더와 16비트 GGUF가 각각 약 24GB라 디스크 여유를 먼저 본다.

## 9. 정리

학습 서버의 학교 데이터와 결과물을 지우고 인스턴스를 중지한다(콘솔에서).

```bash
rm -rf ~/data ~/runs ~/merged ~/model_work ~/model_work_smoke
```
