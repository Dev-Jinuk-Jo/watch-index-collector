# Watch Index Collector

공식 사이트의 HTML을 수집하고 파싱하는 독립 워커입니다. Watch Index Backend의 내부 수집 API에서 작업을 받아 원문과 추출 결과를 돌려줍니다. 워커에 데이터베이스 연결 정보는 필요하지 않습니다.

## 실행

백엔드에서 내부 수집 API를 활성화한 뒤 아래 환경 변수를 설정합니다.

|               환경 변수               |                  값                  |
|-----------------------------------|-------------------------------------|
| `WATCH_INGESTION_API_URL`         | 백엔드의 HTTPS 주소 또는 로컬 루프백 HTTP 주소     |
| `WATCH_COLLECTOR_REVISION`        | 배포할 수집기 정의의 양의 정수 리비전               |
| `WATCH_COLLECTOR_WORKERS`         | 병렬 워커 수. 범위 1~4, 기본값 4              |
| `WATCH_INGESTION_BROWSER_HOSTS`   | Go 전송 도우미를 사용할 정확한 호스트 이름의 쉼표 구분 목록 |
| `WATCH_INGESTION_BROWSER_COMMAND` | 위 목록을 설정한 경우 실행할 Go 도우미 파일의 경로      |

개발 환경에서는 `mise run dev`로 실행합니다. 배포용 패키지는 `mise run build`로 만들고 `build/libs/watch-index-collector-0.0.1-SNAPSHOT.jar`를 실행합니다.

Go 도우미를 함께 빌드할 때는 Go가 설치된 환경에서 `ORG_GRADLE_PROJECT_browserFetcher=true mise run build`를 실행합니다. 생성되는 `build/browser-fetch/watch-browser-fetch`는 워커 JAR과 별도로 배포합니다.

## 검증

`mise run check`로 포맷, 린트와 테스트를 확인합니다. 테스트는 저장된 공식 HTML과 로컬 HTTP 서버를 사용합니다.

## 백엔드 연결

백엔드의 `ingestion-api` 프로필과 내부 커넥터를 사용합니다. URL에는 경로를 제외한 원점만 지정합니다. dev에서는 `https://internal.watch-index.dev.home.arpa`를 사용합니다. 워커에는 DB 자격 증명을 주지 않습니다.

|                    POST 경로                    |              동작              |
|-----------------------------------------------|------------------------------|
| `/api/internal/ingestion/collectors/register` | 기동 시 전체 정의와 목록·상세 연결 관계 등록   |
| `/api/internal/ingestion/tasks/claim`         | 현재 리비전으로 한 건 요청. 작업이 없으면 204 |
| `/api/internal/ingestion/tasks/complete`      | 임대 토큰과 HTML, 추출 결과 또는 실패 보고  |

배포 리비전은 양의 정수로 단조 증가시킵니다. 같은 버전의 복제본은 같은 정의를 등록합니다. 과거 버전으로 되돌릴 때도 더 큰 리비전을 부여합니다. 구버전은 새 작업을 가져갈 수 없으므로 교체 후 종료합니다.

백엔드가 예약, 호스트별 간격, 재시도, 원문 재사용과 결과 저장을 담당합니다. 워커는 요청별로 지정된 다운로드와 파싱만 수행합니다. 저장한 원문을 재추출할 때는 공식 사이트에 요청하지 않습니다.

## GitOps 배포

1. 수집기 저장소의 GitHub Actions가 검사와 Linux AMD64 컨테이너 기동 검증을 수행합니다. `develop`과 `main`의 최신 커밋이 검증을 통과하면 CI가 GHCR에 해당 브랜치 태그를 게시합니다.
2. dev는 `infra-homelab/services/watch-index/overlays/dev/kustomization.yaml`에서 `ghcr.io/dev-jinuk-jo/watch-index-collector`의 `newTag: develop`으로 시작합니다. 클러스터와 Renovate 모두 패키지를 읽을 수 있어야 합니다.
3. 최초 전환 전에 로컬 워커를 정상 종료합니다. 인프라 저장소의 PR에서 `collector.env`의 리비전을 기존 등록값보다 크게 지정하고 `collector.yaml`의 복제본을 1로 변경합니다. 워커 수는 1부터 시작합니다. `collector-root.crt`는 홈랩의 `ansible/files/pki/root_ca.crt`와 일치해야 합니다.
4. Renovate가 첫 PR에서 `newTag: develop@sha256:…`으로 고정합니다. 이후에도 Renovate가 만든 갱신 PR을 검토하고 수동 병합합니다. 별도 `digest` 필드를 추가하면 Renovate가 해당 이미지를 건너뜁니다. 수집기 정의가 바뀌면 이미지 갱신과 함께 리비전을 올립니다.
5. Argo CD가 인프라 저장소의 `main`을 dev에 자동 동기화합니다. 롤백은 Git에서 이전 이미지와 설정을 복원하고 리비전을 더 큰 값으로 지정해 반영합니다.

백엔드가 작업 임대와 예약을 관리합니다. 실패 원문 보조 파일은 Pod의 `/app/.run`에 임시 보관하며 Pod 교체 시 사라집니다. 백엔드가 보존한 원문과 추출 이력은 유지됩니다. 로컬 로그 감시 프로그램은 이미지에 포함되지 않습니다.

## 원문 압축과 기존 자료 전환

공식 응답의 HTTP 압축을 해제한 뒤 16 MiB까지 읽습니다. 워커가 HTML과 접근 제한을 판정하고 Zstd 레벨 3으로 압축합니다. 단일 프레임에 원문 길이와 체크섬을 포함합니다. 저장 본문은 최대 4 MiB입니다. JSON API의 body는 Base64를 사용합니다. 워커가 원문과 저장 바이트의 SHA-256을 각각 계산합니다.

배포 순서는 DB 마이그레이션 V20261221110000, 백엔드, 수집기입니다. 이전 워커를 중지한 뒤 백엔드를 전환합니다. 등록 응답과 작업 요청에서 `X-Collector-Body-Encoding: ZSTD`를 확인합니다. 구버전과 혼합한 상태에서는 새 작업을 받지 않습니다. 기존 NONE 원문은 그대로 재추출할 수 있습니다.

기존 원문을 변환할 때만 백엔드의 `ingestion-api`와 `repack` 프로필을 함께 활성화합니다. 같은 Pod의 전용 워커에 `WATCH_INGESTION_API_URL=http://127.0.0.1:8082`와 `WATCH_COLLECTOR_REPACK_LIMIT`(1~10000)을 지정합니다. 전환 모드는 공식 사이트에 접속하거나 수집 작업을 임대하지 않습니다. 백엔드에서 브랜드 ID 1~42의 삭제되지 않은 NONE 원문을 한 번에 한 건씩 읽습니다. 압축 전 해시와 복원 결과가 일치할 때만 버전을 확인해 교체합니다. 다른 워커와 충돌하거나 검증이 실패하면 중지합니다. 다시 실행하면 남은 NONE 원문부터 처리합니다. 작업이 끝나면 전용 워커와 `repack` 프로필을 제거합니다. 기존 원문 복구를 위해 전환 전 DB 백업을 보관합니다.
