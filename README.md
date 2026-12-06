# OnePlus IL Weather Mod (LSPosed) v1.1.0

מודול LSPosed לאפליקציית מזג האוויר של OnePlus (`net.oneplus.weather`) עם בחירת מקור (IMS + Open-Meteo ECMWF / מקור מקורי) ושליטה לפי עיר ישירות מתוך ההגדרות של האפליקציה.

### מה חדש ב-v1.1.0
- עקיפת MD5 Cache (`addMd5Params` + `forceUpdate`) כך שכל החלפת מקור + משיכה למטה מרעננת מיד בלי לחכות לשרת.
- תיקון זמני זריחה ושקיעה (מילישניות מול שניות) ותיקון חותמת הזמן "הנתונים שוחררו לפני X דקות".
- הרצת בקשות הרשת ב-Thread רקע ייעודי (`ExecutorService`) למניעת `NetworkOnMainThreadException`.
- הודעת Toast קצרה בכל רענון + שורת "עדכון אחרון" בהגדרות שמראה בדיוק איזה מקור נטען.
