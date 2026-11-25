/* @file DialogAnnotations.java
 *
 * @author marco corvi
 * @date nov 2011
 *
 * @brief TopoDroid survey shot dialog
 * --------------------------------------------------------
 *  Copyright This software is distributed under GPL-3.0 or later
 *  See the file COPYING.
 * --------------------------------------------------------
 */
package com.topodroid.TDX;

import com.topodroid.util.TDLog;
import com.topodroid.ui.MyDialog;
import com.topodroid.prefs.TDSetting;


// import android.app.Activity;
// import android.app.Dialog;
import android.os.Bundle;
import android.content.Context;

// import android.content.Intent;

// import android.widget.TextView;
import android.widget.EditText;
import android.widget.Button;
import android.view.View;
// import android.view.View.OnKeyListener;
// import android.view.KeyEvent;


class DialogAnnotations extends MyDialog // Activity
                        implements View.OnClickListener
{
  // private TextView mTVtitle;   // dialog title
  private EditText mETtext;       // annotation text
  private final String mName;     // survey name 

  /** cstr
   * @param context   context
   * @param name      survey name
   */
  DialogAnnotations( Context context, String name )
  {
    super( context, null, R.string.DialogAnnotations ); // null app
    mName = name;
  }

  /** load the survey note
   */
  private void load( )
  {
    String note = SurveyAssets.readNote(mName);
    if (note != null) mETtext.setText(note);
  }

  /** save the survey note
   */
  private boolean save()
  {
    if ( TDSetting.WITH_IMMUTABLE && ! TDInstance.isSurveyMutable ) {
      TDToast.makeWarn("Immutable survey");
      return false;
    }
    try { SurveyAssets.writeNote(mName,mETtext.getText().toString(),false); return true; }
    catch (com.topodroid.store.StoreException e) { TDToast.makeBad(e.getMessage()); return false; }
  }

  /** append a text to the annotation
   * @param name    survey name
   * @param text    text to append
   */
  public static void append( String name, String text )
  {
    try { SurveyAssets.writeNote(name,text,true); }
    catch (com.topodroid.store.StoreException e) { TDToast.makeBad(e.getMessage()); }
  }

// -------------------------------------------------------------------
  @Override
  protected void onCreate(Bundle savedInstanceState) 
  {
    super.onCreate(savedInstanceState);
    initLayout( R.layout.distox_annotations, R.string.title_note );

    // mTVtitle  = (TextView) findViewById(R.id.note_title );
    mETtext   = (EditText) findViewById(R.id.note_text );
    // mButtonCancel = (Button) findViewById(R.id.button_cancel );

    // Bundle extras = getIntent().getExtras();
    // String title  = extras.getString( TopoDroidApp.TOPODROID_SURVEY );
    // mTVtitle.setText( mName );
    setTitle( R.string.title_note );

    load();

    ( (Button) findViewById(R.id.button_ok ) ).setOnClickListener( this );
    ( (Button) findViewById(R.id.button_cancel ) ).setOnClickListener( this );
  }

  /** implement response to user tap action
   * @param v    tapped view
   */
  @Override
  public void onClick(View v) 
  {
    // When the user clicks, just finish this activity.
    // onPause will be called, and we save our data there.
    if ( v.getId() == R.id.button_ok ) {
      if (!save()) return;
    }
    // R.id.button_cancel dismiss
    dismiss();
  }

}


