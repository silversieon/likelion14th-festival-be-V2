# LLD-0011: 주문 생성 시 메뉴의 부스 소속 검증

| 항목 | 내용 |
|---|---|
| 상태 | 구현 완료 |
| 작성일 | 2026-11-30 |
| 작성자 | 코딩 에이전트 (Claude) |
| 관련 이슈 | [#30](https://github.com/silversieon/likelion14th-festival-be-V2/issues/30) |
| 관련 ADR | 해당 없음 (사용자 지시 기반) — 지시: "2(주문 생성 시 메뉴의 부스 소속 검증) 진행해". 수정 방향은 policy 13.2가 이미 정했다("조회 후 소속을 검증하도록 고쳐야 한다") |
| 작업 갈래 | 기타 (보안 결함 수정) |
| 관련 도메인 | order |

## 1. 개요 및 범위

비로그인 경로 `POST /api/booths/{boothId}/orders`는 요청 메뉴들이 `{boothId}` 부스의 메뉴인지 확인하지 않는다(policy 13.2, 부록 #1). ADR-0008로 주문에 `booth_id`가 생겼기 때문에, 다른 부스 메뉴가 섞이면 **주문은 A 부스에, 메뉴 판매 집계는 B 부스에** 잡혀 데이터가 어긋난다.

- 범위: `OrderValidator`에 소속 검증을 추가하고, `OrderProcessor`에서 주문 저장 전에 호출한다. 에러 코드 1개를 추가한다.
- 범위 밖: 에러 코드 체계 정리(api-conventions 10장의 기존 불일치), 주문 API 스펙 문서 신설(#9)

### 현재 상태 (Before)

```java
List<BoothMenu> boothMenus = boothMenuRepository.findAllById(boothMenuIds);
if (boothMenus.size() != boothMenuIds.size()) throw RESOURCE_NOT_FOUND;   // 개수만 비교
```

## 2. 데이터 모델

변경 없음.

### 2.3 비즈니스 규칙

- **R1** 주문의 모든 메뉴는 경로의 부스(`boothId`)에 속해야 한다. 하나라도 다른 부스 메뉴면 주문 전체를 거절한다.
- **R2** 검증은 주문·항목을 **저장하기 전에** 한다. 거절되면 아무것도 남지 않는다(트랜잭션 롤백에 기대지 않고 저장 자체를 하지 않는다).
- **R3** 검증 순서: 메뉴 존재(기존) → **부스 소속(신규)** → 운영일 → 시간대·품절 → 가격. 다른 부스 메뉴를 받은 요청에 그 메뉴의 품절·가격 오류를 알려 주지 않기 위해 소속을 먼저 본다.

## 3. 클래스 / 시그니처 정의

```java
// OrderValidator
public void validateBoothMenusBelongToBooth(Long boothId, List<BoothMenu> boothMenus);
// 다른 부스 메뉴가 있으면 CustomException(OrderErrorCode.ORDER_MENU_NOT_IN_BOOTH)

// OrderErrorCode
ORDER_MENU_NOT_IN_BOOTH("ORDER_40011", "해당 부스의 메뉴가 아닌 메뉴가 포함되어 있습니다.", HttpStatus.BAD_REQUEST)

// OrderProcessor.processOrder — getBoothMenus 직후
orderValidator.validateBoothMenusBelongToBooth(boothId, boothMenus);
```

`BoothMenu.getBooth().getId()`는 지연 로딩 프록시의 식별자라 추가 쿼리가 나가지 않는다.

## 6. API 명세

주문 API 스펙 문서(`docs/api-spec/order.md`)는 아직 없다(#9). 응답 계약 변화는 다음과 같다: 다른 부스 메뉴가 포함되면 **400**, message "해당 부스의 메뉴가 아닌 메뉴가 포함되어 있습니다." 공통 envelope는 그대로다.

## 7. 영속성 / 스키마 변경

없음.

## 11. 트랜잭션 / 동시성

변경 없음. 메뉴의 부스는 바뀌지 않으므로 검증과 저장 사이의 경합이 없다.

## 12. 예외 및 에러 정책

| 조건 | 에러 | HTTP |
|---|---|---|
| 요청 메뉴 중 하나라도 `boothId` 소속이 아님 | `ORDER_MENU_NOT_IN_BOOTH` (`ORDER_40011`) | 400 |

## 13. 테스트 계획

### 13.1 단위 테스트

| # | 대상 | 동작 |
|---|---|---|
| U1 | `OrderValidator` | 모든 메뉴가 그 부스 소속이면 통과한다 |
| U2 | `OrderValidator` | 다른 부스 메뉴가 하나라도 섞이면 `ORDER_MENU_NOT_IN_BOOTH`를 던진다 |
| U3 | `OrderProcessor` | 소속 검증에 실패하면 주문·항목·단위를 하나도 저장하지 않는다 |

### 13.3 분산 환경 검증

- Nginx `:8888`로 다른 부스 메뉴를 섞어 주문하면 400이 오고 `orders`에 행이 생기지 않는다. 같은 부스 메뉴만 담으면 201이다.

### 13.4 결과 (2026-11-30)

- 단위 테스트 U1~U3 통과, `./gradlew test` 전체 통과.
- 분산 검증 (앱 3대 + Nginx `:8888`): 부스 21 경로에 부스 22 메뉴를 섞은 주문은 **거절됐고 `orders` 증가 0**이었다. 같은 부스 메뉴만 담은 주문은 201이었다(검증 주문은 취소, 임시 운영일 행은 삭제).
- ⚠️ 응답 상태는 **400이 아니라 500**이었다. 원인은 이 변경이 아니라 기존 `IdempotencyAspect`다. 주문 생성의 모든 예외를 `RuntimeException`으로 감싸서, 모든 주문 검증 오류가 500으로 나간다. 서킷브레이커·재시도 조건이 얽혀 있어 별도 이슈 **#31**로 분리했다.

## 14. 미해결 질문

- HTTP 상태를 400으로 바로잡는 일은 #31에서 한다.
