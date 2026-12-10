# Imagen Docker: Microservicio de inferencia y reentrenamiento ML (FastAPI + Scikit-Learn)
# Se usa python:3.12-slim porque cuenta con wheels precompilados para numpy y
# scikit-learn, manteniendo la imagen ligera y rápida de construir.
FROM python:3.12-slim

# Evita generar archivos .pyc innecesarios y fuerza logs en tiempo real hacia Docker
ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

WORKDIR /app

# Se copian e instalan las dependencias para aprovechar la caché de capas de Docker
# (si solo se editan train.py o app.py, no vuelve a descargar scikit-learn)
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt

# Se copia el código del pipeline de reentrenamiento Champion-Challenger y la API
COPY train.py app.py ./

# Se crea el directorio donde se montará el volumen compartido con el host
RUN mkdir -p /app/artifacts

# Puerto interno de FastAPI (mapeado en docker-compose.yml)
EXPOSE 8000

# Arranca Uvicorn escuchando en todas las interfaces de la red interna neto_net
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8000"]