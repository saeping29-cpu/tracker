LineTracker 공/노볼 + 스트라이크/볼 통합 변경 파일

1) 압축 안의 app 폴더를 tracker 저장소의 app 폴더 위에 덮어씁니다.
2) 기존 app/src/main/assets/model.tflite는 그대로 유지합니다.
3) GitHub Actions에서 Build APK를 실행합니다.

표시:
- AI BALL/NO_BALL 확률
- STRIKE?/STRIKE/BALL/UNKNOWN

현재 model.tflite는 과거 학습 규칙(ball=0)을 사용하므로 model_labels.txt가 ball_output=0입니다.
새 통합 모델(ball=1)로 교체할 때는 model_labels.txt를 ball_output=1로 변경해야 합니다.
자동 타격은 안전을 위해 기존 설정을 유지하며, 이번 변경은 판정 표시/로그가 우선입니다.
