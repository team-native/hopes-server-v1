# Hopes 1.5 API

신규 기능명세 HOP-01~06의 서버 구현. 기존 Bearer 인증과 JSON DTO 직접 반환 방식을 유지한다. 모든 신규 API는 로그인해야 사용할 수 있다. 오류 응답은 `code`, `message`, 검증 실패 시 `errors`를 포함한다. `code`는 HTTP 상태명이다. 기존 앱의 텍스트 채팅 요청은 그대로 사용할 수 있다.

## 구현 범위

| 기능 | 서버 구현 | 앱에서 해야 하는 작업 |
|---|---|---|
| 이미지·PDF | 검증, 비공개 파일 저장, 메타데이터/열람/미전송 삭제, 채팅 원자 연결, 선택된 AI 공급자 입력 전달, 이전 첨부 재조회 | 카메라/사진/파일 선택, 미리보기, 업로드·분석 진행과 재시도 UI |
| 학과·전공 | 활성 카탈로그, 독립 선택과 null 해제, 사용자별 서버 저장, 질문 맥락 반영 | 독립 선택 컨트롤, 비활성 선택 재선택 안내 |
| 질문 추천 | 기본/학과/전공/조합, 갱신 토큰·제외 ID, 기본 목록 대체, 명시적 동의에 따른 최근 질문 기반 템플릿 순위 | 추천 선택은 입력창만 채우고 자동 전송하지 않기 |
| Markdown | 원문 보존, contentFormat, 문단·목록·코드 형식 프롬프트 | 안전한 Markdown 렌더러, 코드 가로 스크롤·복사, 라이트/다크, HTML 실행 금지·링크 scheme 검증 |
| 익명 커뮤니티 | 게시판, 글/댓글 CRUD, 최신순 검색·페이지, 멱등 좋아요·취소, 신고, 내 이력 | 목록/상세/작성/신고 화면 |
| 현재 위치 | 정적 학교 기준 자료 조회, 오차·측정 시각을 고려한 비교, 대화 소유권 검증, 공개 승인 도면 조회 | CoreLocation 권한·측정, 지도 마커·오차 범위, 권한 거부 안내 |
| 교내 길찾기 | 장소 목록·검색, 출발(장소 또는 도면 위 좌표)→도착 최단 경로, 층·건물별 구간과 도면 정보, 엘리베이터 전용 | 출발·도착 선택, 구간별 도면 이미지 위에 path 선 그리기, 단계 안내 |

GPS로 층·교실을 확정하지 않는다. QR/비콘, 실내 자동 추적, 커뮤니티 이미지·답글·운영자 제재 화면은 포함하지 않는다. 위치 요청은 LLM/대화/Discord/DB로 전달하거나 저장하지 않는다. 배포 프록시에서도 요청 본문을 로깅하지 않아야 한다.

## API 흐름

위치 질문에 채팅 도면 카드를 연결하는 요청·응답은 [CHAT_LOCATION_CARDS.md](CHAT_LOCATION_CARDS.md)를 참고한다. assistant 메시지의 `location`에 목적지 도면·좌표가 포함되며, `navigationOrigin`을 전달하면 `location.route`도 반환한다. 앱에서 이 필드를 별도 카드로 렌더링해야 한다.

1. `GET /api/departments`, `GET /api/specialties`의 ID를 사용한다. 전체는 `null`. 학과와 전공 ID를 서로 대신 쓸 수 없다. 초기 전공 목록은 명세의 예시를 seed로 제공하며 DB의 `is_active`로 비활성화할 수 있다.
2. `GET/PATCH /api/chat-preferences`로 선택을 저장한다. `{"departmentId":1,"specialtyIds":[104,105]}`처럼 전공을 여러 개 저장한다. 생략한 필드는 유지하고, `specialtyIds: []`로 전공을 해제한다. ID는 양수, 최대 20개이며 중복은 첫 등장 순서로 정리한다. 응답의 `specialtyIds`는 전체 선택, 기존 `specialtyId`는 첫 선택(없으면 null)이다. 기존 단일 `specialtyId`와 null 해제도 지원한다. 둘을 함께 보내면 단일 ID는 배열 첫 항목과 같아야 한다(불일치 400). 비활성/종류 불일치 ID는 409다. 기존 사용자 프로필의 major를 덮어쓰지 않는다. 질문/추천 요청에는 사용할 ID를 명시적으로 전달한다.
3. `GET /api/question-recommendations?departmentId=1&specialtyIds=104,105&limit=4` (또는 `specialtyIds=104&specialtyIds=105`). 선택한 전공 중 하나라도 맞는 추천을 후보로 사용한다. 기존 단일 `specialtyId`도 지원한다. 반환된 `nextRefreshToken`을 다음 요청의 `refreshToken`으로 보내고 직전 노출 ID를 `excludeIds=1,2`로 보낸다. 전체 후보가 부족하면 이전 항목이 다시 나올 수 있다. limit 기본 4, 최대 20, 제외 ID 최대 100. 맞춤 후보가 없으면 기본 목록과 `fallbackUsed=true`.
4. 개인화는 `GET/PUT /api/privacy/recommendation-consent`. 현재 `policyVersion`을 읽고 `{ "enabled": true, "policyVersion": "1" }`로 동의한다. false로 철회하면 즉시 이력을 사용하지 않는다. 정책 버전이 바뀌면 재동의가 필요하다. 최근 3개 대화에서 각각 최근 10개 메시지 중 사용자 질문만 읽어 기존 추천 템플릿의 순위를 조절하며 별도 질문/파생 이력을 저장하지 않는다. 기본 동의는 false.
5. `POST /api/attachments`에 multipart `file`, 선택적으로 `clientRequestId`를 보낸다. 유효한 PNG/JPEG/PDF만 READY가 된다. HEIC/GIF/WebP와 암호화·손상 PDF는 거부한다. 원본 파일 이름은 경로를 제거하며 실제 저장 키는 무작위 UUID다. 다운로드는 Bearer 인증이 필요하고 no-store다.
6. `POST /api/chats/{id}/messages` 예시:

```json
{
  "content": "이 자료 요약해줘",
  "attachmentIds": [101, 102],
  "departmentId": 1,
  "specialtyIds": [104, 105],
  "clientRequestId": "client-generated-uuid"
}
```

텍스트는 필수다. 첨부만 전송은 아직 허용하지 않는다. AI 호출 성공 후 사용자 메시지·첨부 연결·답변을 한 트랜잭션에서 저장한다. 실패 시 연결하지 않아 재시도할 수 있다. 동일 대화의 같은 재시도 키와 같은 요청은 기존 결과를 반환하며 다른 본문은 409다. 경쟁 요청의 중복 키/첨부 연결 충돌도 409이며 재시도 후 기존 결과를 조회할 수 있다. AI 응답이 없는 비활성 모드에서 첨부 분석을 성공 처리하지 않는다(503). 동기 API이므로 요청 중 상태는 앱이 표시하고 저장 완료 응답의 analysisStatus는 COMPLETED다. 별도 비동기 작업 API는 없다.

질문 응답과 `GET /api/chats/{id}`에 attachments, analysisStatus, contentFormat이 추가된다. 첨부 만료 후에는 메타데이터가 EXPIRED이고 previewUrl은 null이다. 현재 요청과 최근 대화 첨부를 합쳐 설정된 개수·전체 용량 안에서 선택된 AI 공급자에 전달한다. 오래되거나 만료된 파일은 후속 분석에서 제외될 수 있다. AI 답변은 MARKDOWN, 사용자 질문은 PLAIN_TEXT다. 링크 URL은 공개 URL이 아니므로 앱이 인증 헤더로 파일을 가져와야 한다.

## 커뮤니티

### 인기순과 조회수

`GET /api/community/posts?sort=POPULAR`로 인기순을 조회한다. 기본 `sort=LATEST`는 기존 최신순이며, 값은 대소문자를 구분하지 않는다. 이외 값은 400이다. boardId, keyword, page, size를 함께 사용할 수 있고 필터링 후 전체 결과에서 정렬·페이지를 적용한다.

인기 점수는 `좋아요 수 × 10 + 누적 조회수`이다. 동점이면 좋아요 수 → 조회수 → 작성일 → ID 내림차순이다. 전체 기간 누적 기준이며 최근 기간 제한이나 최소 좋아요 조건은 없다. 좋아요 취소는 즉시 반영한다. 삭제·운영자 숨김 글은 제외한다.

글 목록과 상세에 `viewCount`, `popularityScore`가 추가된다. `GET /api/community/posts/{postId}`에 성공한 다른 계정의 상세 조회를 한국 시각 하루 한 번 집계한다. 작성자 본인, 미인증·실패 요청, 목록 조회, 작성·수정·좋아요 응답은 집계하지 않는다. 같은 글에 동시에 들어와도 중복 집계하지 않는다. 과거 조회수는 복원하지 않고 배포 후부터 0으로 시작한다.

중복 방지 자료(게시글 ID·회원 ID·조회 날짜)는 다음 날 04:10 KST 정리하고 누적 집계만 유지한다. 탈퇴 시 해당 회원의 중복 방지 자료는 삭제하지만 누적 조회수는 줄이지 않는다. 계정 재가입 등 모든 조작을 완전히 방지하는 시스템은 아니며, 10회 조회와 1개 좋아요가 같은 가중치다. 앱 담당자는 인기글 화면에서 `sort=POPULAR`를 명시해야 한다.

- `GET /api/community/boards`: 전체 및 사용자 테이블에 존재하는 기수의 게시판을 생성/조회한다. 다른 기수 게시판도 열람·작성 가능하다. 게시판 cohort는 작성자 기수가 아니다.
- `/posts`: GET 목록·검색, POST 작성. `/posts/{postId}`: GET 상세, PATCH 수정, DELETE 삭제.
- `/posts/{postId}/comments`: GET 목록, POST 작성. `/comments/{commentId}`: PATCH 수정, DELETE 삭제.
- `/posts/{postId}/like`: PUT 등록, DELETE 취소. 같은 요청 반복과 동시 요청에 대해 사용자별 1개만 저장한다.
- `/reports`: POST `{targetType:"POST" 또는 "COMMENT",targetId,reasonCode,detail?}`. reasonCode는 SPAM/ABUSE/PRIVACY/OTHER. 접수 202, 중복 409. 접수 시점의 제목·본문을 증거로 복사해 둔다. 자동 숨김은 하지 않는다.
- `/me/posts`, `/me/comments`: GET 본인 기록. 타인 userId를 받지 않는다. 삭제된 원 게시글의 제목은 null로 반환한다.
- 글 제목 200자, 본문 10,000자, 댓글/신고 상세 2,000자, 검색어 200자. page 기본0, size 기본20/최대100. 게시글 최신순, 댓글 오래된순이며 ID를 보조 정렬로 사용한다. 작성/댓글 분당20회, 좋아요 분당60회, 신고 분당10회.
- 일반 응답에는 작성자 내부 ID·실명·학번·이메일·기수·지속 익명번호를 포함하지 않는다. isMine은 UI용이며 서버가 변경 권한을 다시 확인한다. 게시글·댓글 삭제는 삭제 상태로 바꾸고 내용을 비운다. 운영자가 숨긴 글·댓글은 작성자를 포함한 일반 사용자에게 404이며 목록·검색·내 기록·댓글 수에서 빠진다. 글쓰기 정지 중에는 글·댓글 작성과 수정이 403이다(열람·좋아요·신고·삭제는 가능).

## 커뮤니티 운영자

Swagger UI는 `/swagger-ui/index.html`, OpenAPI JSON은 `/v3/api-docs`에서 확인한다. 운영자 API는 `커뮤니티 운영자` 그룹에 모이며 실제 호출에는 ADMIN 계정의 Bearer 토큰이 필요하다.

운영자는 `users.account_role='ADMIN'`인 계정이다. API로 지정하지 않으며 DB에서 직접 바꾼다. 권한은 매 요청 DB에서 읽으므로 회수하면 즉시 적용된다. `/api/admin/**`는 운영자가 아니면 403이다.

- `GET /api/admin/community/reports?status=RECEIVED|RESOLVED|DISMISSED&page&size`: 최신순 신고 목록. 같은 대상 신고 수 포함.
- `GET /api/admin/community/reports/{reportId}`: 신고 상세. `evidence`(신고 시점 내용), `currentTarget`(현재 상태: 삭제·숨김 여부와 내용), 같은 대상 신고 수, 작성자의 누적 제재 횟수, 처리 기록.
- `POST /api/admin/community/reports/{reportId}/actions`: `{action, memo?, days?}`. 모든 성공한 조치는 처리 기록(운영자 ID, 시각, 메모)에 남는다.

| action | 동작 |
|---|---|
| HIDE / RESTORE | 대상 글·댓글 숨김 / 복구. 내용은 보존된다 |
| WARN | 작성자에게 경고 기록(이용 제한 없음) |
| SUSPEND | 작성자 커뮤니티 글쓰기 정지, `days` 1~365 필수 |
| RESOLVE / DISMISS | 처리 완료 / 기각으로 닫기. 이미 닫힌 신고는 409 |
| REOPEN | 닫힌 신고 다시 열기. 증거가 파기된 신고는 409 |

운영자 응답에도 신고자·작성자의 계정 정보는 없다. 제재는 신고 대상의 작성자에게 적용된다. 처리 완료·기각 후 `COMMUNITY_EVIDENCE_RETENTION_DAYS`(기본 365일)가 지나면 매일 04:30(KST)에 증거와 신고 상세를 지운다. 처리 전 신고는 지우지 않는다. 작성자가 탈퇴하면 글·제재는 함께 삭제되고 신고 증거는 남는다. 운영자가 탈퇴하면 처리 기록의 운영자 ID만 비워진다. 신고자가 탈퇴하면 그 신고와 처리 기록이 함께 삭제된다(V7 외래키).

## 운영 설정

운영 DB는 Flyway V5~V8에서 카탈로그·선택·추천·동의·커뮤니티·첨부와 메시지 재시도 컬럼을 추가한다. H2와 MySQL 스크립트는 분리되어 있다. 서버 시작 시 자동 적용되므로 배포 전 DB 백업과 MySQL 검증이 필요하다. 사용자를 삭제하면 신규 데이터도 FK CASCADE로 제거된다. 첨부 실제 파일은 정기 정리된다.

| 환경 변수 | 초기값 |
|---|---|
| ATTACHMENT_DIRECTORY | ./data/attachments |
| ATTACHMENT_MAX_FILE_BYTES | 5,242,880 (5MiB) |
| ATTACHMENT_MAX_COUNT | 3 |
| ATTACHMENT_MAX_TOTAL_BYTES | 12,582,912 (12MiB) |
| ATTACHMENT_MAX_PDF_PAGES | 50 |
| ATTACHMENT_RETENTION_HOURS | 720 (30일) |
| ATTACHMENT_USER_QUOTA_BYTES | 104,857,600 (100MiB) |
| ATTACHMENT_MULTIPART_MAX_FILE_SIZE | 10MB |
| ATTACHMENT_MULTIPART_MAX_REQUEST_SIZE | 11MB |
| RECOMMENDATION_POLICY_VERSION | 1 |
| COMMUNITY_EVIDENCE_RETENTION_DAYS | 365 |
| CAMPUS_DATA_PATH | 빈 값: 기준 자료 미등록 503 |
| CAMPUS_MAX_ACCURACY_METERS | 100 |
| CAMPUS_MAX_AGE_SECONDS | 120 |
| CAMPUS_NAVIGATION_PATH | 빈 값: 길찾기 503 (CAMPUS_DATA_PATH 필요) |

파일 한도와 보관기간 등은 명세에서 미확정이어서 위 값을 초기 운영값으로 선택했다. 운영 확정 정책에 맞게 조정한다. 첨부 디렉터리는 정적 웹서버에서 공개하지 않는 서버 전용 디렉터리/영속 볼륨이어야 한다. 서버가 여러 대면 같은 비공개 파일 볼륨을 사용해야 한다. 1시간마다 만료 파일/메타데이터가 사라진 파일을 정리한다. 삭제 직후 물리 파일 정리까지 최대 약 1시간의 유예가 있다. 디렉터리와 DB는 함께 백업해야 한다. HEIC 변환과 별도 악성파일 검사 엔진은 포함하지 않는다.

## 학교 기준 자료

`CAMPUS_DATA_PATH`의 로컬 JSON 파일에 검증된 정적 자료를 등록한다. 실제 좌표를 임의로 넣지 않았다. 구조:

```text
source, note
school: { id, name, boundary?, source? }            # 또는 기존 latitude/longitude/radiusMeters
buildings: [{ id, name, latitude?, longitude?, coordinateSource?, publicationApproved, source?,
  floors: [{ floor, facilities: [시설명], facilitiesPublic, note? }],
  floorPlans: [{ id, floor, label, url?: HTTPS URL, facilities?, publicationApproved?, source? }]
}]
```

건물 좌표는 선택이며, 넣으면 `coordinateSource`가 필요하다. 층(`floors`)은 건물·층·시설 정보이고 `GET /api/campus/map`의 각 건물에 포함된다. `facilitiesPublic=false`인 층은 층 이름만 응답하고 시설 목록은 빈 배열이다. 도면(`floorPlans`)의 `floor`는 등록된 층이어야 한다.

학교 경계는 `school.boundary`로 등록한다. 기존 평면 형식(`school.latitude/longitude/radiusMeters`)도 그대로 읽어 같은 원형 경계로 처리한다. 두 형식을 함께 쓰면 시작 시 거부한다.

```text
boundary: { type: "CIRCLE", center: { latitude, longitude }, radiusMeters, source }
boundary: { type: "POLYGON", points: [{ latitude, longitude }, ...], source }
```

좌표는 출처를 확인할 수 있는 값만 등록하며 `source`(boundary 또는 school)가 비어 있으면 시작 시 거부한다. POLYGON은 서로 다른 꼭짓점 3개 이상, 면적이 있고 변이 교차하지 않아야 한다(첫 점을 마지막에 반복해도 된다). 다각형 판정은 측정 위치 기준 국소 평면에서 ray casting으로 안팎을 구하고, 가장 가까운 변까지의 거리와 GPS 오차를 비교한다. 원형과 같은 규칙으로 오차 범위 전체가 안이면 NEAR_SCHOOL, 전체가 밖이면 OUTSIDE, 겹치면 UNKNOWN이다. 경계 좌표가 없는 자료도 로딩할 수 있으며, 이때 지도 응답은 `locationCheckAvailable=false`이고 위치 비교만 503이다. 도면 공개 여부는 도면별 `publicationApproved`로 정하고, 없으면 건물의 `publicationApproved`(기본 false)를 따른다. 승인된 도면에는 HTTPS url이 필요하다. `GET /api/campus/buildings/{id}/floor-plans`는 승인된 도면만 응답하며, 도면에 시설 목록이 없으면 연결된 층의 공개 시설 목록을 붙인다. 승인되지 않은 도면은 개수·층·URL을 포함해 응답하지 않는다. 응답 reason: 승인된 도면이 있으면 AVAILABLE, 도면은 등록됐지만 승인된 것이 없으면 available=false/items=[]/NOT_APPROVED, 도면이 없으면 available=false/items=[]/NOT_REGISTERED. 미승인 도면에 대해 403을 반환하던 이전 동작은 200 + NOT_APPROVED로 바뀌었다. 현재 층을 알아내는 기능은 없다.

### 등록된 기준 자료 (`ops/campus/gsm-campus.json`)

`CAMPUS_DATA_PATH=ops/campus/gsm-campus.json`으로 지정한다(.env.example에 주석으로 표시). 공개 건축 도면은 없어서 학교 홈페이지용 배치도 이미지 3장(금봉관, 본관·실습동, 동행관)을 보고 건물 → 층 → 시설 목록으로 옮겼다. 건물 id: 1 본관(1~4F), 2 실습동(1~3F), 3 금봉관(1~4F), 4 동행관(1~5F).

- 학교 좌표·경계와 건물 좌표는 출처가 있는 값을 받지 못해 비워 두었다. 지도 응답은 `locationCheckAvailable=false`이고 위치 비교는 503이다. 측량값·공식 지도 등 출처를 확인한 뒤 `school.boundary`(POLYGON 권장)와 `source`를 넣는다.
- 배치도 이미지는 공개 승인 전이라 층마다 도면 항목만 `publicationApproved=false`, url 없이 등록했다. 도면 조회는 모두 NOT_APPROVED다. 승인되면 이미지를 HTTPS로 호스팅하고 해당 도면에 url과 `publicationApproved=true`를 넣는다.
- 동행관 3~5F는 기숙사 층으로 보여 `facilitiesPublic=false`로 두었다. 2F의 201~213호·세탁실 등 기숙사로 보이는 칸과 판독이 불확실한 칸('프로그래밍 역습1실'로 보임)은 공개 목록에서 뺐다. 각 층 `note`에 판독 메모를 남겼고 note는 응답하지 않는다.
- 일반 계단·출입문은 시설 목록에서 뺐다(건물 간 연결계단은 포함).

`POST /api/campus/location-check` 또는 `/api/chats/{id}/location-check`에 latitude, longitude, horizontalAccuracyMeters, measuredAt(ISO 8601)을 보낸다. 오래된 측정은 422, 30초보다 미래 시각/잘못된 좌표는 400, 기준 자료 미등록은 503. 정확도 초과는 LOW_ACCURACY, 오차 범위 전체가 학교 안이면 NEAR_SCHOOL, 전체가 밖이면 OUTSIDE, 경계와 겹치면 UNKNOWN. 응답 카드는 일시적으로 표시하며 원 좌표를 저장하지 않는다.

## 교내 길찾기

`CAMPUS_NAVIGATION_PATH=ops/campus/gsm-navigation.json`으로 켠다(`CAMPUS_DATA_PATH`도 필요). 현재 위치는 GPS로 알 수 없어서 사용자가 고른 장소나 도면 위에서 누른 점을 출발지로 쓴다.

- `GET /api/campus/navigation/places?q=` : 길찾기에 쓸 수 있는 장소 목록. `id, name, type(ROOM·RESTROOM·AREA·ENTRANCE·STAIR·ELEVATOR), buildingId, buildingName, floor, floorPlanId, note`
- `GET /api/campus/navigation/route?from=&to=&elevatorOnly=false` : `from`/`to`는 장소 id(`main-3F-01`) 또는 도면 위 좌표(`main-3F@120.5,98`, 도면 원본 픽셀 기준)

응답 요약:

```text
from, to: { id?, name?, type?, buildingName?, floor, floorPlanId, x, y, area?: {x,y,width,height}, note? }
distanceMeters, floorsMoved, estimatedSeconds, outdoorEstimated, elevatorOnly
legs: [
  { type: "INDOOR", floorPlan: { id, label, url, width, height, floor, group, buildingId },
    path: [{x,y}, ...], next: null | {type:"STAIR"|"ELEVATOR", toFloor} | {type:"OUTDOOR", toGroup} },
  { type: "OUTDOOR", from: {placeId,name,buildingName}, to: {...}, distanceMeters, estimated: true, note }
]
steps: ["3F 2학년 1반에서 출발", "계단으로 1F 이동", "1F 교무실 도착"]
```

앱은 legs를 순서대로 보여 준다. INDOOR 구간은 `floorPlan.url` 이미지를 띄우고 path 좌표를 `x × 화면 너비 / floorPlan.width`, `y × 화면 높이 / floorPlan.height`로 바꿔 선으로 잇는다. 첫 구간은 출발 층, 마지막 구간은 도착 층 도면이며, 계단으로 지나치기만 하는 중간 층은 보내지 않는다. `from.area`·`to.area`로 출발·도착 방을 강조할 수 있다. 오류: 출발=도착·형식 오류·도면 밖 좌표 400, 없는 장소·미승인 도면 404, 경로 없음(예: 엘리베이터만으로 금봉관 위층) 422, 자료 미등록 503.

계산 방식: 각 도면의 복도 중심선(가로·세로 꺾은선)을 그래프로 만들고, 방마다 문 → 중심선 연결선을 붙인다. 같은 `link`의 계단·엘리베이터는 위아래 층을, 서로 다른 건물 묶음의 출입문은 실외 간선(추정 거리)으로 잇고 다익스트라로 최단 경로를 구한다. 층 이동 비용은 계단 18m, 엘리베이터 20m로 환산하고, 예상 시간은 도보 1.2m/s, 계단 층당 15초, 엘리베이터 대기 30초 + 층당 5초로 계산한다. 시작할 때 자료를 검증해 시설 목록에 없는 이름, 시설 비공개 층의 장소, 비스듬한 복도, 다른 곳과 이어지지 않는 장소가 있으면 서버를 시작하지 않는다.

공개 원칙: 길찾기는 `gsm-campus.json`에서 공개 승인되고 url이 있는 도면만 쓴다. 미승인 도면의 장소와 경유 경로는 차단한다. 학교 공식 공개 PDF에서 추출한 도면 13장을 제공하며 동행관 3~5F의 공개 호실 번호·계단·엘리베이터를 검색·길찾기에 연결한다. 입주자·배정 정보는 포함하지 않는다. `GET /api/campus/floor-plans/{planId}/image`는 Bearer 인증이 필요하다. 2F의 생활관 영역은 이미지에서 제거했다. 원본 출처와 이미지 해시는 `ops/campus/floorplan-sources.json`에 있다. 채팅의 `FLOOR_OVERVIEW` 응답은 `floorPlans`로, 목적지 카드는 `candidates`로 내려간다.

`GET /api/campus/navigation/route?from=main-3F-01&to=main-1F-02`는 본관 3F의 2학년 1반에서 본관 1F 보건실까지 안내한다. `to.area`는 실제 도면에서 보건실 방 영역이다. `distanceEstimated`, `geometryEstimated`는 true이며 축척·문 위치·실외 거리가 실측값이라는 뜻으로 표시하면 안 된다. `positionSource=USER_SELECTED_FLOORPLAN`이므로 앱은 출발 층과 도면 위 위치를 명시해야 한다. GPS로 실내 층을 자동 식별하는 기능은 아니다.

### 길찾기 자료 (`ops/campus/gsm-navigation.json`)

배치도 PNG 13장 중 시설 공개 층 10장(본관·실습동 1~4F, 금봉관 1~4F, 동행관 1~2F)의 방·복도를 원본 픽셀 좌표로 옮겼다. 장소 153곳. 확인이 필요한 가정:

- 배치도에 문 위치가 없어 복도에 가장 가까운 방 테두리를 문으로 봤다. 복도에 직접 닿지 않는 방(실습동 준비실·창고, 금봉관 조리원실·영양상담실·무대·방송실·체육실·창고)은 `door`와 `note`로 지나가는 방을 적었다.
- 축척은 교실 폭 약 9m 기준 추정값(0.14m/px)이다. 건물 사이 실외 거리는 100m 추정값이며 응답에 `estimated`로 표시한다.
- 금봉관 '본관 연결계단'은 금봉관 2F↔3F만 이었다. 본관 몇 층과 이어지는지 확인되면 link를 추가한다.
- 동행관 1F 동쪽 계단과 2F 동쪽 계단은 도면 위치가 달라 같은 계단인지 확인이 필요하다. 동행관 3~5F(기숙사)와 2F 호실은 넣지 않았다. 당직실·외부 연결 계단·옥상은 출입 위치를 판단할 수 없어 뺐다.

## 검증 범위

`mvn test` / `mvn package`. H2에서 실제 Flyway 마이그레이션과 JPA schema validate, MockMvc HTTP 계약·소유권·익명성·재시도·동시 좋아요, PNG/PDF 파일 검증, Fake AI Client로 바이너리 전달/실패 처리를 검증한다. 실제 OpenAI 호출과 키 연결은 보류 상태이며 자동 테스트에서는 모의 HTTP 서버로 계약만 검증한다. 앱 UI와 운영 MySQL·GSMSV 배포 확인은 별도다.

실제 MySQL 검증은 `MySqlMigrationVerificationTest`로 한다. 평소에는 건너뛰며, 로컬 `.env`에 `DATABASE_USERNAME`/`DATABASE_PASSWORD`를 넣고 `MYSQL_VERIFY=true mvn -Dtest=MySqlMigrationVerificationTest test`로 실행한다(접속 주소 `MYSQL_VERIFY_HOST`, 기본 localhost:3306). `hopes_migtest_`로 시작하는 DB만 다시 만들며 운영 DB에는 연결하지 않는다. 확인 내용: 빈 DB에 V1~최신 적용과 utf8mb4·한글 seed, V4 데이터가 있는 DB에 서버를 띄워 V5~최신 적용 후 기존 로그인·대화·메시지 동작, 1.5 데이터를 가진 대화·계정 삭제가 외래키에 막히지 않음, 첨부 정리가 메타데이터가 사라진 파일만 지움.

## OpenAI 전환 상태

기본 선택 모드는 auto다. OPENAI_API_KEY와 OPENAI_CHAT_MODEL이 모두 있으면 OpenAI, 하나라도 없으면 기존 Gemini를 사용한다. Gemini 키·모델도 없으면 AI는 비활성화된다. 실제 OpenAI 키·모델 연결은 보류다. 호출 실패에 따른 공급자 재전송은 하지 않으며 설정 변경 시 재시작한다. README의 설정 표와 모의 HTTP 검증 범위를 참고한다. 로컬 E5 임베딩·급식·기존 앱 DTO는 유지한다.

## 학과·전공·추천 데이터 보강

V9 마이그레이션에서 학과 3개·전공 9개의 관심 분야 설명을 보강하고 추천 질문 66개를 추가했다. 기존 17개 ID를 유지해 총 83개다. 기본 질문 8개, 학과별 4개씩, 전공별 4개씩, 학과·전공 독립 조합 27개별 1개씩 제공한다. 학교의 공식 교육과정이나 확인되지 않은 시설 정보를 추가한 것은 아니다.

H2에서 V1~V9 적용과 전체 질문 중복·길이·카탈로그 참조·27개 조합의 누락 여부를 검증한다. MySQL용 V9도 같은 DML이지만 운영 MySQL 적용은 아직 확인하지 않았다.

운영자 조치는 신고 행 잠금으로 직렬화하고, 숨김·복구는 작성자 수정과 같은 게시글·댓글 행 잠금을 사용한다. 동시 처리 완료·기각 요청 중 뒤 요청은 409이며, 수정과 숨김이 겹쳐도 수정 본문을 덮어쓰지 않는다.

## 공개 시설 검색과 채팅 근거

`GET /api/campus/facilities?keyword=보건실&buildingId=1&floor=1F`는 인증이 필요하다. 필터는 선택이며 keyword는 시설명·건물명 부분 검색(최대 100자), floor는 층 이름(최대 20자, 대소문자 무시)이다. 응답은 `{items:[{buildingId,buildingName,floor,name}],total}`이다. 비공개 층의 시설·내부 메모·미승인 도면은 검색에 포함하지 않는다. 기준 자료 미등록은 503, 없는 건물 ID는 404다.

채팅은 질문에 등장하는 건물명·시설명과 일치하는 공개 시설 정보만 시스템 근거에 덧붙인다. 기숙사 비공개 시설과 메모는 전달하지 않으며 도면 이미지·길찾기·GPS 위치를 생성하지 않는다. 외부 AI 키가 없어도 시설 검색 API 자체는 사용할 수 있다.


## Inquiry reply email

`POST /api/setting/inquiry` accepts an optional `replyEmail` (valid email, up to 255 characters).

```json
{"content":"Please help with login", "replyEmail":"reply@example.com"}
```

Omitting it or sending null uses the authenticated account email for new inquiries. Empty/blank or invalid addresses return 400. Existing inquiries retain null; their account email remains available through the inquiry owner. The response stays 202. This endpoint stores the inquiry only; it does not send an acknowledgment or an answer email. An operator reply workflow is not implemented.

### 채팅 답변 좋아요

- `PUT /api/chats/{chatId}/messages/{messageId}/like`로 저장하고 `DELETE`로 취소한다. 성공 시 204이며 재요청도 같은 결과를 유지한다.
- 본인의 해당 대화에 있는 AI 답변만 평가할 수 있다. 다른 계정의 대화, 해당 대화에 없는 메시지, 사용자 질문은 404다.
- 대화 조회와 메시지 전송 응답의 `messages[].likedByMe`로 상태를 복원한다. 이전 메시지와 사용자 질문의 기본값은 false다.

### 앱 알림과 공지

모든 API에 Bearer 토큰이 필요하다.

| 메서드·경로 | 동작 |
| --- | --- |
| `GET /api/notifications?page=0&size=20` | 내 알림 최신순 조회. `items`, `page`, `size`, `hasNext` 반환. |
| `GET /api/notifications/unread-count` | 내 안 읽은 알림 수를 `unreadCount`로 반환. |
| `PATCH /api/notifications/{id}/read` | 내 알림을 읽음 처리. 이미 읽은 경우에도 204. |
| `PATCH /api/notifications/read-all` | 내 알림을 모두 읽음 처리하고 204 반환. |
| `DELETE /api/notifications/{id}` | 내 알림만 삭제하고 204 반환. |
| `GET /api/announcements/{id}` | `id`, `category`, `title`, `body`, `publishedAt` 반환. |
| `POST /api/admin/announcements` | 운영자 전용. `title`(120자), `body`(10,000자), 선택 `category`를 입력받아 공지 등록, 게시 시점의 회원에게 알림 생성, 공지 상세와 201 반환. |

알림 항목은 `id`, `type`, `title`, `body`, `read`, `createdAt`, `chatId`, `announcementId`를 포함한다. 대상 ID가 없는 경우 null이다. 다른 계정 알림에 대한 읽음·삭제 요청은 404다.

- `ANSWER`: 답변 저장 시 생성. `chatId`로 대화 이동.
- `PROFILE`: 프로필 값이 바뀐 경우 생성. 앱 프로필 수정 화면으로 이동.
- `ANNOUNCEMENT`(기본 공지), `ADMISSION`(입학 안내): 운영자가 게시할 때 생성. `announcementId`로 상세 이동.
- 알림은 앱 목록에 제공되며 APNs 연동은 없다. 알림은 90일 후 정리되며, 공지 본문은 알림 삭제와 독립적으로 보관한다.
