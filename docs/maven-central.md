# Maven Central 릴리스

최초 좌표는 `io.github.universe-labs-oss:constellation:0.0.1`이며 라이선스는 Apache-2.0이다.

## 최초 설정

1. [Central Portal](https://central.sonatype.com/publishing/namespaces)에서 조직 네임스페이스 `io.github.universe-labs-oss`의 발행 권한을 확인한다. 개인 계정의 네임스페이스와 구분한다.
2. [사용자 토큰](https://central.sonatype.com/account)을 생성한다. 로그인 비밀번호 대신 토큰의 사용자명과 암호를 사용한다.
3. GnuPG에서 암호가 있는 서명 키를 준비한다. 기존 키가 없다면 `gpg --full-generate-key`로 RSA 4096 키를 만들고 `gpg --list-secret-keys --fingerprint`로 지문을 확인한다.
4. GitHub 저장소 Settings → Environments에 `maven-central`을 생성하고 릴리스 태그와 승인자를 제한한다. 환경 Secrets에 `CENTRAL_USERNAME`, `CENTRAL_PASSWORD`, `SIGNING_PASSWORD`를 등록한다. 마지막 값은 PGP 키 암호다.
5. 아래 명령으로 공개키를 게시하고 비밀키는 터미널에 출력하지 않고 환경 Secret에 등록한다. `FINGERPRINT`는 실제 키 지문으로 설정한다.

```bash
set -o pipefail
gpg --keyserver hkps://keyserver.ubuntu.com --send-keys "${FINGERPRINT:?}"
gpg --armor --export-secret-keys "$FINGERPRINT" | gh secret set SIGNING_KEY --env maven-central
```

## 릴리스

`./gradlew clean test publishToMavenLocal`로 로컬 검증한다. `SIGNING_KEY`(ASCII 비밀키)와 `SIGNING_PASSWORD`를 안전하게 환경 변수로 제공하면 `./gradlew clean test centralBundle`로 서명된 ZIP을 로컬에서 생성할 수 있다. 두 명령 모두 Central에 업로드하지 않는다.

워크플로와 변경 사항을 포함하는 릴리스 커밋에서 `build.gradle` 버전과 일치하는 태그를 푸시하면 **검증 후 자동 공개**된다. 공개된 버전은 덮어쓸 수 없다.

```bash
git tag v0.0.1
git push origin v0.0.1
```

Actions에서 `PUBLISHED`를 확인한다. 업로드 후 시간 초과가 발생하면 재실행 전에 Central Portal에서 해당 deployment ID의 상태를 확인한다.
