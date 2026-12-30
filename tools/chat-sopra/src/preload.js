const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('chatSopra', {
  leggiImpostazioni: () => ipcRenderer.invoke('leggiImpostazioni'),
  salvaImpostazioni: (imp) => ipcRenderer.invoke('salvaImpostazioni', imp),
  alternaBlocco: () => ipcRenderer.send('alternaBlocco'),
  ridimensiona: (dati) => ipcRenderer.send('ridimensiona', dati),
  su: (tipo, fn) => ipcRenderer.on(tipo, (_e, dati) => fn(dati)),
});
